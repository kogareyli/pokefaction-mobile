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

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.coroutine.TaskFlowExecutor
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.account.isLocalAccount
import com.movtery.zalithlauncher.game.version.installed.Version
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.movtery.zalithlauncher.ui.components.AppAlertDialog
import com.movtery.zalithlauncher.ui.components.rememberDialogMaxHeight
import com.movtery.zalithlauncher.ui.components.imePanAnchor
import com.movtery.zalithlauncher.ui.components.ImePanContainer
import com.movtery.zalithlauncher.ui.components.AppDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxHeight
import com.movtery.zalithlauncher.ui.screens.content.elements.TitleTaskFlowDialog
import com.movtery.zalithlauncher.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal val OR = Color(0xFFF5B50C)
internal val NOIR = Color(0xFF0E0E0E)
internal val GRIS = Color(0xFFB9B4A8)

/** Installation en cours (gardée hors de l'écran : elle continue si l'écran est recréé). */
object InstallationEnCours {
    private val portee = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val executeur = MutableStateFlow<TaskFlowExecutor?>(null)
    val erreur = MutableStateFlow<String?>(null)

    fun lancer(context: Context, puisJouer: (Version) -> Unit) {
        if (executeur.value != null) return
        val app = context.applicationContext
        val ex = TaskFlowExecutor(portee)
        executeur.value = ex
        portee.launch {
            val etapes = try {
                withContext(Dispatchers.IO) { InstallationPokeFaction.etapes(app, portee) }
            } catch (e: Exception) {
                Logger.error("PokeFaction", "Préparation de l'installation impossible", e)
                executeur.value = null
                erreur.value = e.message ?: "Installation impossible. Vérifie ta connexion internet."
                return@launch
            }
            ex.addPhases(etapes)
            ex.executePhasesAsync(
                onComplete = {
                    portee.launch {
                        val version = rafraichir()
                        executeur.value = null
                        if (version != null) puisJouer(version)
                        else erreur.value = "PokéFaction est installé, mais introuvable. Relance l'application."
                    }
                },
                onError = { e ->
                    portee.launch {
                        executeur.value = null
                        erreur.value = (e.message ?: e.toString()) + "\nRéessaie : ce qui est déjà téléchargé est gardé."
                    }
                },
                onCancel = { portee.launch { executeur.value = null } }
            )
        }
    }

    fun annuler() {
        executeur.value?.cancel()
        executeur.value = null
    }

    /** Relit la liste des versions et choisit PokeFaction. */
    suspend fun rafraichir(): Version? {
        VersionsManager.refresh("PokeFaction", trySetVersion = PokeFaction.NOM_VERSION)
        return withTimeoutOrNull(30_000) {
            VersionsManager.versions.first { liste -> liste.any { InstallationPokeFaction.estPokeFaction(it) } }
                .first { InstallationPokeFaction.estPokeFaction(it) }
        }
    }
}

/**
 * Accueil PokéFaction (remplace la grille de cartes de Zalith) : logo, compte, gros bouton JOUER.
 */
@Composable
fun PanneauPokeFaction(
    isVisible: Boolean,
    onLaunchGame: (Version) -> Unit,
    toAccountManageScreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val portee = rememberCoroutineScope()
    val compte by AccountsManager.currentAccountFlow.collectAsState()
    val versions by VersionsManager.versions.collectAsState()
    val executeur by InstallationEnCours.executeur.collectAsState()
    val erreur by InstallationEnCours.erreur.collectAsState()

    var connexionOuverte by remember { mutableStateOf(false) }
    var maintenance by remember { mutableStateOf<String?>(null) }
    var versionSession by remember { mutableStateOf(0) } // force la relecture de l'état du compte après connexion

    LaunchedEffect(isVisible) {
        if (isVisible) {
            maintenance = runCatching { PokeFactionApi.config() }.getOrNull()
                ?.takeIf { it.maintenance }?.messageMaintenance
        }
    }

    val installee = versions.any { InstallationPokeFaction.estPokeFaction(it) }
    val connecte = remember(compte, versionSession) { PokeFactionComptes.estConnecte(compte) }

    val jouer: () -> Unit = {
        when {
            !connecte -> connexionOuverte = true
            maintenance != null -> InstallationEnCours.erreur.value = maintenance
            !installee -> InstallationEnCours.lancer(context, onLaunchGame)
            else -> {
                val v = InstallationPokeFaction.version()
                if (v != null) {
                    VersionsManager.saveCurrentVersion(PokeFaction.NOM_VERSION)
                    onLaunchGame(v)
                } else {
                    InstallationEnCours.lancer(context, onLaunchGame)
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = NOIR.copy(alpha = 0.88f),
            contentColor = Color.White,
            border = BorderStroke(1.dp, OR.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.pf_logo),
                    contentDescription = "PokéFaction",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.heightIn(max = 96.dp)
                )
                Text(
                    text = if (PokeFaction.estThor) "${PokeFaction.SERVEUR} · édition Thor" else PokeFaction.SERVEUR,
                    color = OR,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )

                maintenance?.let {
                    Text(text = it, color = OR, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                }

                Text(
                    text = when {
                        compte == null -> "Pas connecté"
                        connecte -> "Connecté : ${compte?.username}"
                        else -> "${compte?.username} : pas encore relié à un compte PokéFaction"
                    },
                    color = GRIS,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!installee) {
                    Text(
                        text = "Premier lancement : environ 1 Go à télécharger (Wi-Fi conseillé).",
                        color = GRIS,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = jouer,
                    enabled = executeur == null,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = OR, contentColor = NOIR)
                ) {
                    Text(
                        text = when {
                            !connecte -> "SE CONNECTER"
                            !installee -> "INSTALLER ET JOUER"
                            else -> "JOUER"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val c = compte
                            if (connecte && c != null && c.isLocalAccount()) {
                                portee.launch {
                                    runCatching { PokeFactionComptes.deconnecter(c) }
                                    versionSession++
                                }
                            } else {
                                connexionOuverte = true
                            }
                        },
                        border = BorderStroke(1.dp, OR.copy(alpha = 0.6f))
                    ) {
                        Text(text = if (connecte && compte?.isLocalAccount() == true) "Se déconnecter" else "Compte PokéFaction", color = OR)
                    }
                    OutlinedButton(onClick = toAccountManageScreen, border = BorderStroke(1.dp, GRIS.copy(alpha = 0.4f))) {
                        Text(text = "Autres comptes", color = GRIS)
                    }
                }
            }
        }
    }
    Text(
        text = "Version modifiée non officielle de Zalith Launcher 2 (Unofficial Modified Version), sous licence GPL-3.0.",
        color = GRIS.copy(alpha = 0.8f),
        textAlign = TextAlign.Center,
        fontSize = 10.sp,
        modifier = Modifier.padding(top = 4.dp)
    )
    }

    if (connexionOuverte) {
        DialogueConnexion(
            onFini = { reussi ->
                connexionOuverte = false
                versionSession++
                if (reussi && executeur == null) jouer()
            }
        )
    }

    executeur?.let { ex ->
        val taches by ex.tasksFlow.collectAsState()
        if (taches.isNotEmpty()) {
            TitleTaskFlowDialog(
                title = "Installation de PokéFaction",
                tasks = taches,
                onCancel = { InstallationEnCours.annuler() }
            )
        }
    }

    erreur?.let { texte ->
        AppAlertDialog(
            onDismissRequest = { InstallationEnCours.erreur.value = null },
            title = { Text("PokéFaction") },
            text = { Text(texte) },
            confirmButton = {
                TextButton(onClick = { InstallationEnCours.erreur.value = null }) { Text("OK") }
            }
        )
    }
}

/** Connexion / création du compte PokéFaction (pseudo + mot de passe, comme sur le launcher PC). */
@Composable
private fun DialogueConnexion(onFini: (Boolean) -> Unit) {
    val portee = rememberCoroutineScope()
    val liens = LocalUriHandler.current
    var inscription by remember { mutableStateOf(false) }
    var pseudo by remember { mutableStateOf("") }
    var mdp by remember { mutableStateOf("") }
    var mdp2 by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var enCours by remember { mutableStateOf(false) }

    fun valider() {
        val p = pseudo.trim()
        val faute = PokeFactionComptes.verifierSaisie(p, mdp, mdp2, inscription)
        if (faute != null) {
            message = faute
            return
        }
        enCours = true
        message = null
        portee.launch {
            try {
                PokeFactionComptes.connecter(p, mdp, inscription)
                onFini(true)
            } catch (e: Exception) {
                val texte = e.message ?: "Connexion impossible."
                message = if (texte.contains("Microsoft")) {
                    "$texte\nSur téléphone, la connexion Microsoft n'est pas possible : choisis un mot de passe sur pokefaction.com/compte (entre avec le code /site du jeu), puis connecte-toi ici avec ton pseudo."
                } else texte
            } finally {
                enCours = false
            }
        }
    }

    // Même principe que les fenêtres de saisie de Zalith : la fenêtre remonte au-dessus du clavier
    AppDialog(
        onDismissRequest = { if (!enCours) onFini(false) },
        properties = DialogProperties(decorFitsSystemWindows = false)
    ) {
        ImePanContainer(
            modifier = Modifier
                .heightIn(max = rememberDialogMaxHeight())
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .padding(all = 6.dp)
                    .widthIn(max = 520.dp)
                    .heightIn(max = (maxHeight - 12.dp).coerceAtMost(rememberDialogMaxHeight()))
                    .wrapContentHeight(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        if (inscription) "Créer mon compte PokéFaction" else "Compte PokéFaction",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth().imePanAnchor(),
                        value = pseudo,
                        onValueChange = { pseudo = it.trim().take(16) },
                        label = { Text("Pseudo") },
                        singleLine = true,
                        enabled = !enCours,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next)
                    )
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth().imePanAnchor(),
                        value = mdp,
                        onValueChange = { mdp = it },
                        label = { Text("Mot de passe") },
                        singleLine = true,
                        enabled = !enCours,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = if (inscription) ImeAction.Next else ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (!enCours) valider() })
                    )
                    if (inscription) {
                        OutlinedTextField(
                            modifier = Modifier.fillMaxWidth().imePanAnchor(),
                            value = mdp2,
                            onValueChange = { mdp2 = it },
                            label = { Text("Mot de passe (encore)") },
                            singleLine = true,
                            enabled = !enCours,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { if (!enCours) valider() })
                        )
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    if (enCours) CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { inscription = !inscription; message = null }, enabled = !enCours) {
                            Text(if (inscription) "J'ai déjà un compte" else "Créer un compte")
                        }
                        if (!inscription) {
                            TextButton(onClick = { runCatching { liens.openUri(PokeFaction.PAGE_MOT_DE_PASSE) } }, enabled = !enCours) {
                                Text("Mot de passe oublié ?")
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)
                    ) {
                        TextButton(onClick = { onFini(false) }, enabled = !enCours) { Text("Annuler") }
                        Button(enabled = !enCours, onClick = { valider() }) {
                            Text(if (inscription) "Créer le compte" else "Se connecter")
                        }
                    }
                }
            }
        }
    }
}
