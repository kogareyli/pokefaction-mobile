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

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.movtery.zalithlauncher.context.GlobalContext
import com.movtery.zalithlauncher.coroutine.Task
import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.ui.androidText
import com.movtery.zalithlauncher.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "PackPokeFaction"

/**
 * Le pack PokéFaction sur Android : MÊME liste de fichiers que le launcher PC (web/files/manifest.json, lue en direct),
 * moins ce qui est retiré sur Android (web/android/pack-android.json, ou sa copie intégrée à l'APK).
 * Une mise à jour du serveur (nouveau mod, v72…) arrive donc toute seule sur mobile, sans nouvelle APK.
 */
object PackPokeFaction {
    data class Fichier(val path: String, val size: Long, val hash: String, val url: String)

    data class Instance(
        val manifeste: String,
        val minecraft: String,
        val fabric: String,
        val ignores: List<String>
    )

    data class PackAndroid(
        val instance: String,
        val exclus: List<String>,
        val packsActifs: List<String>,
        val packsIncompatibles: List<String>,
        val packsProposes: List<String>,
        val packsRetires: List<String>,
        val ajouts: List<Fichier>
    )

    // ------------------------------------------------------------------ lecture des listes en ligne

    /** Liste Android : en ligne, sinon dernière copie lue, sinon copie intégrée à l'APK. */
    suspend fun packAndroid(): PackAndroid = withContext(Dispatchers.IO) {
        val texte = runCatching { PokeFactionApi.lireTexte("${PokeFaction.URL_PACK_ANDROID}?t=${System.currentTimeMillis()}") }
            .mapCatching { t -> t.also { JsonParser.parseString(it).asJsonObject } } // seulement un JSON valide
            .onSuccess { PokeFactionStockage.packAndroidEnCache = it }
            .getOrNull()
            ?: PokeFactionStockage.packAndroidEnCache
            ?: GlobalContext.assets.open(PokeFaction.PACK_ANDROID_INTEGRE).bufferedReader().use { it.readText() }
        lirePackAndroid(texte)
    }

    fun lirePackAndroid(texte: String): PackAndroid {
        val o = JsonParser.parseString(texte).asJsonObject
        val exclus = o.liste("exclus") + o.liste(if (PokeFaction.estThor) "exclus_thor" else "exclus_normal")
        return PackAndroid(
            instance = o.get("instance")?.asString ?: PokeFaction.NOM_VERSION,
            exclus = exclus.map { it.lowercase() },
            packsActifs = o.liste("packs_actifs"),
            packsIncompatibles = o.liste("packs_incompatibles"),
            packsProposes = o.liste("packs_proposes"),
            packsRetires = o.liste("packs_retires").map { it.lowercase() },
            ajouts = (o.getAsJsonArray("ajouts") ?: JsonArray()).map { it.asJsonObject.enFichier() }
        )
    }

    /** Pack du launcher PC (web/instances) : adresse du manifeste, versions de Minecraft et de Fabric, dossiers « ignorés ». */
    suspend fun instance(nom: String): Instance = withContext(Dispatchers.IO) {
        val o = JsonParser.parseString(PokeFactionApi.lireTexte("${PokeFaction.URL_INSTANCES}?t=${System.currentTimeMillis()}")).asJsonObject
        val i = (o.getAsJsonObject(nom) ?: o.entrySet().firstOrNull()?.value?.asJsonObject)
            ?: throw PokeFactionException("Pack PokéFaction introuvable en ligne.")
        val loader = i.getAsJsonObject("loader")
        Instance(
            manifeste = i.get("url").asString,
            minecraft = loader?.get("minecraft_version")?.asString ?: PokeFaction.MINECRAFT,
            fabric = loader?.get("loader_version")?.asString ?: PokeFaction.FABRIC,
            ignores = i.liste("ignored")
        )
    }

    suspend fun manifeste(url: String): List<Fichier> = withContext(Dispatchers.IO) {
        val lien = if (url.contains('?')) url else "$url?t=${System.currentTimeMillis()}"
        JsonParser.parseString(PokeFactionApi.lireTexte(lien)).asJsonArray.map { it.asJsonObject.enFichier() }
    }

    fun estExclu(chemin: String, pack: PackAndroid): Boolean {
        val c = chemin.lowercase()
        return pack.exclus.any { c.startsWith(it) }
    }

    // ------------------------------------------------------------------ synchronisation des fichiers

    /**
     * Met le dossier du jeu à jour : télécharge ce qui manque ou a changé (empreinte SHA-1 vérifiée), retire les mods
     * qui ne sont plus dans le pack. Les fichiers « ignorés » par le PC (config/, options.txt…) ne sont posés que s'ils
     * manquent : les réglages du joueur ne sont jamais écrasés.
     */
    suspend fun synchroniser(dossierJeu: File, task: Task?) = withContext(Dispatchers.IO) {
        task?.updateMessage(androidText("Lecture de la liste des fichiers PokéFaction…"))
        val pack = packAndroid()
        val instance = instance(pack.instance)
        val tous = manifeste(instance.manifeste)
        val fichiers = (tous.filterNot { estExclu(it.path, pack) } + pack.ajouts)
            .distinctBy { it.path.lowercase() }
        val racine = dossierJeu.canonicalFile.apply { mkdirs() }
        val cache = CacheEmpreintes(File(racine, "pokefaction/empreintes-android.json"))

        // 1. Ce qu'il faut télécharger
        val aFaire = mutableListOf<Pair<Fichier, File>>()
        fichiers.forEachIndexed { n, f ->
            ensureActive()
            val cible = cheminSur(racine, f.path) ?: return@forEachIndexed
            val ignore = estIgnore(f.path, instance.ignores)
            val bon = when {
                !cible.isFile -> false
                ignore -> true // déjà là : le joueur l'a peut-être réglé, on n'y touche pas
                cible.length() != f.size -> false
                else -> cache.empreinte(f.path, cible).equals(f.hash, ignoreCase = true)
            }
            if (!bon) aFaire += f to cible
            if (n % 20 == 0) task?.updateProgress(0.05f * n / fichiers.size)
        }

        // 2. Mods en trop (ancienne version, mod retiré du pack ou retiré sur Android) : effacés, comme sur PC
        val attendus = fichiers.map { it.path.lowercase() }.toSet()
        File(racine, "mods").listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".jar", true) && "mods/${f.name}".lowercase() !in attendus) {
                Logger.info(TAG, "Mod retiré : ${f.name}")
                f.delete()
            }
        }
        // Fichiers du PC retirés sur Android (ex. pack de textures lourd téléchargé par une ancienne version)
        tous.filter { estExclu(it.path, pack) && !it.path.startsWith("config/") }.forEach { f ->
            cheminSur(racine, f.path)?.takeIf { it.isFile && "${f.path}".lowercase() !in attendus }?.let {
                Logger.info(TAG, "Retiré sur Android : ${f.path}")
                it.delete()
            }
        }

        // 3. Téléchargements (4 à la fois)
        val total = aFaire.sumOf { it.first.size }.coerceAtLeast(1L)
        val fait = AtomicLong(0)
        if (aFaire.isNotEmpty()) {
            Logger.info(TAG, "${aFaire.size} fichier(s) à télécharger (${total / 1048576} Mo)")
            task?.updateMessage(androidText("Téléchargement de PokéFaction : ${aFaire.size} fichier(s), ${(total / 1048576).coerceAtLeast(1)} Mo"))
            val limite = Semaphore(4)
            coroutineScope {
                aFaire.map { (f, cible) ->
                    async(Dispatchers.IO) {
                        limite.withPermit {
                            telecharger(f, cible) { n ->
                                val v = fait.addAndGet(n)
                                task?.updateProgress(0.05f + 0.95f * v / total)
                            }
                            cache.noter(f.path, cible, f.hash)
                        }
                    }
                }.awaitAll()
            }
        }
        cache.enregistrer()

        // 4. Réglages de départ (une seule fois) et petits fichiers lus par le mod PokéFaction
        ecrireReglagesDeDepart(racine, pack)
        PokeFactionStockage.derniereSynchro = System.currentTimeMillis()
        task?.updateProgress(1f)
        Logger.info(TAG, "Pack PokéFaction à jour (${fichiers.size} fichiers, ${aFaire.size} téléchargé(s))")
    }

    /** Un chemin du manifeste, jamais en dehors du dossier du jeu. */
    private fun cheminSur(racine: File, chemin: String): File? {
        val f = File(racine, chemin).canonicalFile
        return f.takeIf { it.path.startsWith(racine.path + File.separator) }
    }

    /** Même idée que le launcher PC : un dossier ignoré (« config ») ou un fichier précis (« config/x.json »). */
    private fun estIgnore(chemin: String, ignores: List<String>): Boolean =
        ignores.any { i -> chemin == i || chemin.startsWith("${i.trimEnd('/')}/") }

    private suspend fun telecharger(f: Fichier, cible: File, avance: (Long) -> Unit) {
        var derniere: Exception? = null
        repeat(4) { essai ->
            val tmp = File(cible.parentFile, cible.name + ".pf-tmp")
            var compte = 0L
            try {
                cible.parentFile?.mkdirs()
                val sha1 = MessageDigest.getInstance("SHA-1")
                val req = Request.Builder().url(f.url).build()
                DOWNLOAD_OKHTTP_CLIENT.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    r.body.byteStream().use { entree ->
                        tmp.outputStream().use { sortie ->
                            val tampon = ByteArray(64 * 1024)
                            while (true) {
                                val n = entree.read(tampon)
                                if (n < 0) break
                                sortie.write(tampon, 0, n)
                                sha1.update(tampon, 0, n)
                                compte += n
                                avance(n.toLong())
                            }
                        }
                    }
                }
                val recu = sha1.digest().joinToString("") { "%02x".format(it) }
                if (f.hash.isNotBlank() && !recu.equals(f.hash, ignoreCase = true)) throw IOException("empreinte différente")
                if (cible.exists()) cible.delete()
                if (!tmp.renameTo(cible)) throw IOException("impossible d'écrire ${cible.name}")
                return
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) { tmp.delete(); throw e }
                derniere = e
                avance(-compte)
                tmp.delete()
                Logger.warning(TAG, "Téléchargement raté (${essai + 1}/4) : ${f.path} : ${e.message}")
                kotlinx.coroutines.delay(1500L * (essai + 1))
            }
        }
        throw PokeFactionException("Téléchargement impossible : ${f.path.substringAfterLast('/')} (${derniere?.message}). Vérifie ta connexion et réessaie.")
    }

    // ------------------------------------------------------------------ réglages de départ

    /**
     * Premier lancement seulement (options.txt absent) : réglages pensés pour le téléphone (ou la Thor).
     * Ensuite chacun règle dans le jeu, rien n'est réécrit.
     */
    fun ecrireReglagesDeDepart(racine: File, pack: PackAndroid) {
        val pf = File(racine, "pokefaction").apply { mkdirs() }
        // Packs que le mod PokéFaction coche « une fois » : déjà décidés ici (sinon il remettrait ceux retirés sur Android)
        val proposes = File(pf, "packs-proposes.txt")
        if (!proposes.exists() && pack.packsProposes.isNotEmpty()) proposes.writeText(pack.packsProposes.joinToString("\n"))
        val skin = File(pf, "skin.json")
        if (!skin.exists()) skin.writeText("{\"type\":\"auto\"}")

        val options = File(racine, "options.txt")
        if (options.exists()) return
        val thor = PokeFaction.estThor
        val json = { l: List<String> -> l.joinToString(",", "[", "]") { "\"" + it.replace("\"", "\\\"") + "\"" } }

        // Base : les réglages par défaut du PC (config/defaultoptions/options.txt du pack), puis ce qui change sur téléphone.
        val reglages = LinkedHashMap<String, String>()
        File(racine, "config/defaultoptions/options.txt").takeIf { it.isFile }?.readLines()?.forEach { l ->
            val i = l.indexOf(':')
            if (i > 0) reglages[l.substring(0, i)] = l.substring(i + 1)
        }
        fun listePc(cle: String): List<String> = runCatching {
            JsonParser.parseString(reglages[cle] ?: "[]").asJsonArray.map { it.asString }
        }.getOrDefault(emptyList())
        // Packs : ceux du PC, moins les packs retirés sur Android (sauf liste écrite à la main dans pack-android.json)
        val actifs = pack.packsActifs.ifEmpty { listePc("resourcePacks").filterNot { packRetire(it, pack) } }
        val incompatibles = pack.packsIncompatibles.ifEmpty { listePc("incompatibleResourcePacks").filterNot { packRetire(it, pack) } }

        mapOf(
            "version" to "3955", // Minecraft 1.21.1
            "lang" to "fr_fr",
            "renderDistance" to if (thor) "8" else "6",
            "simulationDistance" to if (thor) "6" else "5",
            "entityDistanceScaling" to if (thor) "1.0" else "0.75",
            "graphicsMode" to "0", // rapide
            "ao" to thor.toString(), // éclairage doux seulement sur la Thor
            "biomeBlendRadius" to if (thor) "1" else "0",
            "mipmapLevels" to if (thor) "2" else "0",
            "renderClouds" to if (thor) "\"fast\"" else "\"false\"",
            "particles" to "1", // réduites
            "entityShadows" to "false",
            "enableVsync" to "false",
            "maxFps" to if (thor) "120" else "60",
            "guiScale" to "0",
            "fullscreen" to "false",
            "screenEffectScale" to "0.5",
            "soundCategory_music" to "0.2",
            "narrator" to "0",
            "narratorHotkey" to "false",
            "onboardAccessibility" to "false",
            "skipMultiplayerWarning" to "true",
            "joinedFirstServer" to "true",
            "tutorialStep" to "none",
            "rawMouseInput" to "false",
            // Accroupi / courir comme dans Minecraft de base : c'est ce qu'attendent les boutons tactiles et la manette du launcher
            "key_key.sneak" to "key.keyboard.left.shift",
            "key_key.sprint" to "key.keyboard.left.control",
            "resourcePacks" to json(actifs),
            "incompatibleResourcePacks" to json(incompatibles)
        ).forEach { (cle, valeur) -> reglages[cle] = valeur }

        options.writeText(reglages.entries.joinToString("\n", postfix = "\n") { "${it.key}:${it.value}" })
        Logger.info(TAG, "Réglages de départ écrits (${if (thor) "Thor" else "mobile"})")
    }

    /** Pack retiré sur Android : fichier exclu (« file/X » et resourcepacks/X exclu) ou pack de mod retiré (packs_retires). */
    fun packRetire(id: String, pack: PackAndroid): Boolean {
        val i = id.lowercase()
        if (i.startsWith("file/")) return estExclu("resourcepacks/" + id.substring(5), pack)
        return pack.packsRetires.any { i.startsWith(it) }
    }

    // ------------------------------------------------------------------ outils

    private fun JsonObject.liste(cle: String): List<String> =
        getAsJsonArray(cle)?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString } ?: emptyList()

    private fun JsonObject.enFichier() = Fichier(
        path = get("path").asString.replace('\\', '/').trimStart('/'),
        size = get("size")?.asLong ?: -1L,
        hash = get("hash")?.asString ?: "",
        url = get("url").asString
    )

    /** Empreintes déjà calculées (taille + date du fichier) : pas besoin de relire 500 Mo à chaque lancement. */
    private class CacheEmpreintes(private val fichier: File) {
        private val donnees: MutableMap<String, String> = runCatching {
            JsonParser.parseString(fichier.readText()).asJsonObject.entrySet().associate { it.key to it.value.asString }.toMutableMap()
        }.getOrElse { mutableMapOf() }
        private val verrou = Any()

        fun empreinte(chemin: String, f: File): String {
            val cle = "${f.length()}:${f.lastModified()}"
            synchronized(verrou) {
                donnees[chemin]?.let { v -> if (v.substringBeforeLast(':') == cle) return v.substringAfterLast(':') }
            }
            val sha1 = MessageDigest.getInstance("SHA-1")
            f.inputStream().use { entree ->
                val tampon = ByteArray(64 * 1024)
                while (true) {
                    val n = entree.read(tampon)
                    if (n < 0) break
                    sha1.update(tampon, 0, n)
                }
            }
            val h = sha1.digest().joinToString("") { "%02x".format(it) }
            synchronized(verrou) { donnees[chemin] = "$cle:$h" }
            return h
        }

        fun noter(chemin: String, f: File, hash: String) {
            synchronized(verrou) { donnees[chemin] = "${f.length()}:${f.lastModified()}:${hash.lowercase()}" }
        }

        fun enregistrer() {
            runCatching {
                fichier.parentFile?.mkdirs()
                val o = JsonObject()
                synchronized(verrou) { donnees.forEach { (k, v) -> o.addProperty(k, v) } }
                fichier.writeText(o.toString())
            }
        }
    }
}
