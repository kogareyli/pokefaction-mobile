/*
 * PokéFaction Mobile — version modifiée (non officielle) de Zalith Launcher 2.
 * Copyright (C) 2026 PokéFaction
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/gpl-3.0.txt>.
 */

package com.movtery.zalithlauncher.pokefaction

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.movtery.zalithlauncher.BuildConfig
import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.path.createOkHttpClientBuilder
import com.movtery.zalithlauncher.ui.components.AppDialog
import com.movtery.zalithlauncher.ui.components.rememberDialogMaxHeight
import com.movtery.zalithlauncher.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Mise à jour de l'appli elle-même (le contenu du jeu, lui, se met à jour tout seul à chaque JOUER).
 *
 * Au démarrage, au plus une fois par jour : lit la dernière release publique de kogareyli/pokefaction-mobile
 * (tag vX.Y.Z) et la compare à la version installée. Si elle est plus récente, propose « Mettre à jour » :
 * télécharge le fichier de CETTE appli (PokeFaction-Mobile.apk, ou PokeFaction-Thor.apk pour la Thor),
 * vérifie sa taille et son empreinte SHA-256 (donnée par GitHub), vérifie que c'est bien la même appli,
 * puis ouvre l'installeur d'Android. Même clé de signature : l'appli est remplacée sans rien perdre
 * (compte, monde, réglages).
 */
object MiseAJourAppli {
    private const val TAG = "PokeFactionMaJ"
    private const val DEPOT = "kogareyli/pokefaction-mobile"
    private const val API_DERNIERE = "https://api.github.com/repos/$DEPOT/releases/latest"
    private const val UN_JOUR = 24L * 60 * 60 * 1000

    /** Fichier de la release pour cette appli (le nom ne doit jamais changer d'une version à l'autre). */
    val nomFichier: String get() = if (PokeFaction.estThor) "PokeFaction-Thor.apk" else "PokeFaction-Mobile.apk"

    /** Une version plus récente trouvée sur GitHub. */
    data class Nouvelle(
        val version: String,
        val url: String,
        val taille: Long,
        val sha256: String?,
        val notes: String
    )

    sealed interface Etat {
        data object Rien : Etat
        data class Proposee(val n: Nouvelle) : Etat
        data class Telechargement(val n: Nouvelle, val recu: Long) : Etat
        data class Verification(val n: Nouvelle) : Etat
        data class Autorisation(val n: Nouvelle, val apk: File) : Etat
        data class Installation(val n: Nouvelle, val apk: File) : Etat
        data class Erreur(val n: Nouvelle?, val message: String) : Etat
    }

    /** Ce que montre la fenêtre (gardé hors de l'écran : survit à la rotation). */
    val etat = MutableStateFlow<Etat>(Etat.Rien)

    private val portee = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var travail: Job? = null
    @Volatile private var dejaVerifie = false

    private val client by lazy {
        createOkHttpClientBuilder { it.callTimeout(20, TimeUnit.SECONDS) }.build()
    }

    // ---------------------------------------------------------------- vérification

    /** Au démarrage de l'appli : une fois par lancement, et au plus une fois par jour (« Plus tard » repousse à demain). */
    fun verifierAuDemarrage(context: Context) {
        if (dejaVerifie) return
        dejaVerifie = true
        val maintenant = System.currentTimeMillis()
        val derniere = PokeFactionStockage.derniereVerifAppli
        if (derniere in 1..maintenant && maintenant - derniere < UN_JOUR) {
            Logger.info(TAG, "Vérification de l'appli déjà faite il y a moins d'un jour")
            return
        }
        val app = context.applicationContext
        portee.launch {
            val n = try {
                chercher(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Pas d'internet, GitHub injoignable… : rien à montrer, on réessaiera au prochain lancement
                Logger.warning(TAG, "Vérification de la version de l'appli impossible", e)
                return@launch
            }
            if (n == null) {
                PokeFactionStockage.derniereVerifAppli = maintenant
            } else if (etat.value == Etat.Rien) {
                // Pas de date notée : tant que le joueur n'a pas répondu, la fenêtre revient au prochain lancement
                etat.value = Etat.Proposee(n)
            }
        }
    }

    /** Bouton « Vérifier les mises à jour » des paramètres. Renvoie null si l'appli est à jour ; lève une exception sans internet. */
    suspend fun verifierMaintenant(context: Context): Nouvelle? {
        val n = chercher(context.applicationContext)
        if (n != null && (etat.value == Etat.Rien || etat.value is Etat.Erreur)) etat.value = Etat.Proposee(n)
        if (n == null) PokeFactionStockage.derniereVerifAppli = System.currentTimeMillis()
        return n
    }

    private suspend fun chercher(app: Context): Nouvelle? {
        val locale = BuildConfig.VERSION_NAME
        val n = derniere()
        if (n == null || !plusRecente(n.version, locale)) {
            Logger.info(TAG, "PokéFaction Mobile est à jour (installée : $locale ; dernière publiée : ${n?.version ?: "aucune pour $nomFichier"})")
            withContext(Dispatchers.IO) { dossier(app).deleteRecursively() } // ménage d'une ancienne mise à jour
            return null
        }
        Logger.info(TAG, "Nouvelle version de PokéFaction Mobile : $locale -> ${n.version} ($nomFichier, ${n.taille} octets)")
        return n
    }

    /** Dernière release publique (les brouillons et préversions ne comptent pas). null : pas de fichier pour cette appli. */
    private suspend fun derniere(): Nouvelle? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(API_DERNIERE)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Cache-Control", "no-cache")
            .build()
        val texte = client.newCall(req).execute().use { r ->
            if (r.code == 404) return@withContext null // aucune release publiée
            if (!r.isSuccessful) throw IOException("GitHub : HTTP ${r.code}")
            r.body.string()
        }
        val o = JsonParser.parseString(texte).asJsonObject
        val tag = o.texte("tag_name") ?: return@withContext null
        val fichier = o.getAsJsonArray("assets")
            ?.mapNotNull { it.takeIf { a -> a.isJsonObject }?.asJsonObject }
            ?.firstOrNull { it.texte("name") == nomFichier }
        if (fichier == null) {
            Logger.info(TAG, "La release $tag n'a pas de fichier $nomFichier")
            return@withContext null
        }
        val taille = fichier.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
        val url = fichier.texte("browser_download_url")
        if (taille <= 0L || url == null) return@withContext null
        Nouvelle(
            version = tag.trim().removePrefix("v").removePrefix("V"),
            url = url,
            taille = taille,
            sha256 = fichier.texte("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(Locale.ROOT),
            notes = o.texte("body")?.trim().orEmpty()
        )
    }

    /** « v1.2.10 » → [1, 2, 10] (ce qui suit un « - » ou un « + » est ignoré). */
    private fun numeros(version: String): List<Int> =
        version.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').substringBefore('+')
            .split('.').map { it.trim().toIntOrNull() ?: 0 }

    /** true si [distante] est plus récente que [locale] (1.0.10 > 1.0.9). */
    fun plusRecente(distante: String, locale: String): Boolean {
        val a = numeros(distante)
        val b = numeros(locale)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    // ---------------------------------------------------------------- actions de la fenêtre

    fun plusTard() {
        travail?.cancel()
        travail = null
        PokeFactionStockage.derniereVerifAppli = System.currentTimeMillis()
        etat.value = Etat.Rien
    }

    fun mettreAJour(context: Context, n: Nouvelle) {
        if (travail?.isActive == true) return
        val app = context.applicationContext
        travail = portee.launch {
            try {
                val apk = withContext(Dispatchers.IO) { telecharger(app, n) }
                etat.value = Etat.Verification(n)
                withContext(Dispatchers.IO) { verifierFichier(app, n, apk) }
                installer(app, n, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch // « Annuler » : l'appel coupé lève une erreur réseau, rien à montrer
                Logger.warning(TAG, "Mise à jour de l'appli impossible", e)
                etat.value = Etat.Erreur(
                    n,
                    (e as? PokeFactionException)?.message
                        ?: "La connexion a été coupée. Réessaie : le téléchargement reprendra où il s'est arrêté."
                )
            }
        }
    }

    /** Ouvre la page d'Android où l'on autorise PokéFaction à installer des applications. */
    fun ouvrirAutorisation(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** Retour dans l'appli (onResume) : si l'autorisation vient d'être donnée, l'installation démarre toute seule. */
    fun auRetour(context: Context) {
        val e = etat.value
        if (e is Etat.Autorisation && context.packageManager.canRequestPackageInstalls()) {
            installer(context, e.n, e.apk)
        }
    }

    fun installer(context: Context, n: Nouvelle, apk: File) {
        if (!apk.isFile) {
            etat.value = Etat.Erreur(n, "Le fichier de la mise à jour a été effacé par Android. Réessaie : il sera retéléchargé.")
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            etat.value = Etat.Autorisation(n, apk)
            return
        }
        etat.value = Etat.Installation(n, apk)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            Logger.info(TAG, "Installeur d'Android ouvert pour la version ${n.version}")
        } catch (e: ActivityNotFoundException) {
            Logger.warning(TAG, "Installeur d'Android introuvable", e)
            etat.value = Etat.Erreur(n, "Android n'a pas ouvert son installeur d'applications. Télécharge la nouvelle version depuis pokefaction.com/mobile et installe-la par-dessus.")
        }
    }

    // ---------------------------------------------------------------- téléchargement et contrôles

    private fun dossier(app: Context) = File(app.cacheDir, "mise-a-jour")

    /** Télécharge l'APK dans le cache privé de l'appli (reprend un téléchargement coupé). */
    private suspend fun telecharger(app: Context, n: Nouvelle): File {
        val dossier = dossier(app).apply { mkdirs() }
        val apk = File(dossier, "PokeFaction-${n.version}.apk")
        val partiel = File(dossier, "${apk.name}.part")
        // Ménage : fichiers d'une autre version
        dossier.listFiles()?.forEach { if (it.name != apk.name && it.name != partiel.name) it.delete() }
        if (apk.isFile && apk.length() == n.taille) return apk // déjà téléchargée (re-vérifiée ensuite)
        apk.delete()

        var deja = if (partiel.isFile && partiel.length() < n.taille) partiel.length() else 0L
        if (deja == 0L) partiel.delete()
        etat.value = Etat.Telechargement(n, deja)

        val req = Request.Builder().url(n.url)
            .apply { if (deja > 0) header("Range", "bytes=$deja-") }
            .build()
        val appel = DOWNLOAD_OKHTTP_CLIENT.newCall(req)
        val contexte = currentCoroutineContext()
        val surAnnulation = contexte[Job]?.invokeOnCompletion { if (it != null) appel.cancel() }
        try {
            appel.execute().use { r ->
                if (!r.isSuccessful) {
                    throw PokeFactionException("Téléchargement impossible (erreur ${r.code}). Réessaie un peu plus tard.")
                }
                if (deja > 0 && r.code != 206) deja = 0L // le serveur repart du début
                r.body.byteStream().use { entree ->
                    FileOutputStream(partiel, deja > 0).use { sortie ->
                        val tampon = ByteArray(64 * 1024)
                        var recu = deja
                        var dernierAffichage = 0L
                        while (true) {
                            contexte.ensureActive()
                            val lu = entree.read(tampon)
                            if (lu < 0) break
                            sortie.write(tampon, 0, lu)
                            recu += lu
                            val t = System.currentTimeMillis()
                            if (t - dernierAffichage >= 200) {
                                dernierAffichage = t
                                etat.value = Etat.Telechargement(n, recu)
                            }
                        }
                    }
                }
            }
        } finally {
            surAnnulation?.dispose()
        }

        val obtenu = partiel.length()
        if (obtenu != n.taille) {
            if (obtenu > n.taille) partiel.delete()
            throw PokeFactionException(
                "Le téléchargement est incomplet (${mo(obtenu)} sur ${mo(n.taille)}). Réessaie : il reprendra où il s'est arrêté."
            )
        }
        if (!partiel.renameTo(apk)) throw PokeFactionException("Impossible d'enregistrer la mise à jour sur le téléphone (plus de place ?).")
        Logger.info(TAG, "Mise à jour téléchargée : ${apk.name} (${apk.length()} octets)")
        return apk
    }

    /** Taille exacte, empreinte SHA-256 de GitHub, même nom d'appli, version pas plus ancienne. */
    private fun verifierFichier(app: Context, n: Nouvelle, apk: File) {
        fun refuser(message: String): Nothing {
            apk.delete()
            throw PokeFactionException(message)
        }
        if (apk.length() != n.taille) {
            refuser("Le fichier téléchargé n'a pas la bonne taille (${mo(apk.length())} au lieu de ${mo(n.taille)}). Réessaie.")
        }
        val attendue = n.sha256
        if (attendue == null) {
            Logger.info(TAG, "GitHub n'a pas donné d'empreinte SHA-256 : taille seulement")
        } else {
            val obtenue = sha256(apk)
            if (!obtenue.equals(attendue, ignoreCase = true)) {
                Logger.warning(TAG, "Empreinte différente : $obtenue au lieu de $attendue")
                refuser("Le fichier téléchargé est abîmé (empreinte différente). Réessaie.")
            }
            Logger.info(TAG, "Empreinte SHA-256 identique à celle de GitHub")
        }
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            ?: refuser("Le fichier téléchargé n'est pas une application Android valide. Réessaie.")
        if (info.packageName != app.packageName) {
            refuser("Le fichier publié n'est pas la bonne application (${info.packageName}). Préviens l'équipe PokéFaction.")
        }
        if (PackageInfoCompat.getLongVersionCode(info) < BuildConfig.VERSION_CODE.toLong()) {
            refuser("Le fichier publié est une version plus ancienne que la tienne. Préviens l'équipe PokéFaction.")
        }
        Logger.info(TAG, "Mise à jour vérifiée : ${info.packageName} ${info.versionName}")
    }

    private fun sha256(fichier: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        fichier.inputStream().use { entree ->
            val tampon = ByteArray(256 * 1024)
            while (true) {
                val lu = entree.read(tampon)
                if (lu < 0) break
                md.update(tampon, 0, lu)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun annuler() {
        travail?.cancel()
        travail = null
        etat.value = Etat.Rien
    }

    fun mo(octets: Long): String {
        val m = octets / 1_048_576.0
        return if (m < 10) String.format(Locale.FRANCE, "%.1f Mo", m) else String.format(Locale.FRANCE, "%.0f Mo", m)
    }

    private fun JsonObject.texte(cle: String): String? =
        get(cle)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
}

/** Fenêtre « Nouvelle version de PokéFaction Mobile » (noir et or), posée au-dessus de tout l'écran principal. */
@Composable
fun DialogueMiseAJour() {
    val etat by MiseAJourAppli.etat.collectAsState()
    val context = LocalContext.current
    val actuelle = BuildConfig.VERSION_NAME

    when (val e = etat) {
        is MiseAJourAppli.Etat.Rien -> Unit

        is MiseAJourAppli.Etat.Proposee -> FenetreMiseAJour(
            titre = "Nouvelle version de PokéFaction Mobile",
            onFermer = { MiseAJourAppli.plusTard() },
            secondaire = "Plus tard" to { MiseAJourAppli.plusTard() },
            principal = "Mettre à jour" to { MiseAJourAppli.mettreAJour(context, e.n) }
        ) {
            Texte("La version ${e.n.version} est disponible (tu as la $actuelle).")
            Texte("Téléchargement : ${MiseAJourAppli.mo(e.n.taille)}, Wi-Fi conseillé. La nouvelle version s'installe par-dessus : ton compte, ton monde et tes réglages sont gardés.")
            if (e.n.notes.isNotBlank()) {
                Text(
                    text = e.n.notes.take(700),
                    color = GRIS,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        is MiseAJourAppli.Etat.Telechargement -> FenetreMiseAJour(
            titre = "Téléchargement de la mise à jour",
            onFermer = {},
            secondaire = "Annuler" to { MiseAJourAppli.annuler() },
            principal = null
        ) {
            val fraction = if (e.n.taille > 0) (e.recu.toFloat() / e.n.taille).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = OR,
                trackColor = OR.copy(alpha = 0.18f)
            )
            Texte("${MiseAJourAppli.mo(e.recu)} sur ${MiseAJourAppli.mo(e.n.taille)} (${(fraction * 100).toInt()} %)")
            Texte("Garde l'appli ouverte pendant le téléchargement.", GRIS)
        }

        is MiseAJourAppli.Etat.Verification -> FenetreMiseAJour(
            titre = "Vérification du fichier",
            onFermer = {},
            secondaire = null,
            principal = null
        ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = OR, trackColor = OR.copy(alpha = 0.18f))
            Texte("Encore quelques secondes…", GRIS)
        }

        is MiseAJourAppli.Etat.Autorisation -> FenetreMiseAJour(
            titre = "Une autorisation à donner (une seule fois)",
            onFermer = { MiseAJourAppli.plusTard() },
            secondaire = "Plus tard" to { MiseAJourAppli.plusTard() },
            principal = "Ouvrir les réglages" to { MiseAJourAppli.ouvrirAutorisation(context) }
        ) {
            Texte("La mise à jour est téléchargée. Pour l'installer, Android doit autoriser PokéFaction à installer des applications :")
            Texte("1. Appuie sur « Ouvrir les réglages ».\n2. Active « Autoriser depuis cette source ».\n3. Reviens dans l'appli : l'installation démarre toute seule.")
        }

        is MiseAJourAppli.Etat.Installation -> FenetreMiseAJour(
            titre = "Mise à jour prête",
            onFermer = { MiseAJourAppli.plusTard() },
            secondaire = "Plus tard" to { MiseAJourAppli.plusTard() },
            principal = "Installer" to { MiseAJourAppli.installer(context, e.n, e.apk) }
        ) {
            Texte("Android te demande de confirmer : appuie sur « Mettre à jour » (ou « Installer »), puis sur « Ouvrir ».")
            Texte("Si Play Protect prévient, appuie sur « Plus de détails » puis « Installer quand même » : l'appli n'est simplement pas sur le Play Store.", GRIS)
            Texte("Rien ne s'est ouvert ? Appuie sur « Installer ».", GRIS)
        }

        is MiseAJourAppli.Etat.Erreur -> FenetreMiseAJour(
            titre = "Mise à jour impossible",
            onFermer = { MiseAJourAppli.plusTard() },
            secondaire = "Plus tard" to { MiseAJourAppli.plusTard() },
            principal = e.n?.let { n -> "Réessayer" to { MiseAJourAppli.mettreAJour(context, n) } }
        ) {
            Texte(e.message)
        }
    }
}

@Composable
private fun Texte(texte: String, couleur: Color = Color.White) {
    Text(text = texte, color = couleur, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun FenetreMiseAJour(
    titre: String,
    onFermer: () -> Unit,
    secondaire: Pair<String, () -> Unit>?,
    principal: Pair<String, () -> Unit>?,
    contenu: @Composable ColumnScope.() -> Unit
) {
    AppDialog(
        onDismissRequest = onFermer,
        properties = DialogProperties(dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier
                .padding(all = 6.dp)
                .widthIn(max = 520.dp)
                .heightIn(max = rememberDialogMaxHeight() - 12.dp),
            shape = RoundedCornerShape(18.dp),
            color = NOIR,
            contentColor = Color.White,
            border = BorderStroke(1.dp, OR.copy(alpha = 0.7f)),
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp)) {
                // Le texte défile si l'écran est petit ; les boutons restent toujours visibles en bas
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(text = titre, color = OR, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    contenu()
                }
                if (secondaire != null || principal != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        secondaire?.let { (texte, action) ->
                            TextButton(onClick = action) { Text(texte, color = GRIS) }
                        }
                        principal?.let { (texte, action) ->
                            Button(
                                onClick = action,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OR, contentColor = NOIR)
                            ) {
                                Text(texte, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
