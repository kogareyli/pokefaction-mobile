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
import com.google.gson.JsonObject
import com.movtery.zalithlauncher.coroutine.TaskFlowExecutor
import com.movtery.zalithlauncher.coroutine.addTask
import com.movtery.zalithlauncher.coroutine.buildPhase
import com.movtery.zalithlauncher.game.account.Account
import com.movtery.zalithlauncher.game.addons.modloader.fabriclike.fabric.FabricVersion
import com.movtery.zalithlauncher.game.addons.modloader.fabriclike.fabric.FabricVersions
import com.movtery.zalithlauncher.game.download.game.GameDownloadInfo
import com.movtery.zalithlauncher.game.download.game.GameInstaller
import com.movtery.zalithlauncher.game.path.getVersionsHome
import com.movtery.zalithlauncher.game.version.installed.SettingState
import com.movtery.zalithlauncher.game.version.installed.Version
import com.movtery.zalithlauncher.game.version.installed.VersionConfig
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.movtery.zalithlauncher.ui.androidText
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.utils.platform.getMaxMemoryForSettings
import com.movtery.zalithlauncher.utils.platform.getTotalMemory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.math.min

private const val TAG = "InstallationPokeFaction"

/**
 * Installation de PokéFaction (Minecraft + Fabric, puis le pack) et préparation de chaque lancement
 * (pack à jour + ticket de connexion), utilisée par l'écran d'accueil et par le lancement du jeu.
 */
object InstallationPokeFaction {
    fun dossierVersion(): File = File(getVersionsHome(), PokeFaction.NOM_VERSION)

    fun estInstallee(): Boolean = VersionsManager.isVersionExists(PokeFaction.NOM_VERSION, checkJson = true)

    fun version(): Version? = VersionsManager.versions.value.firstOrNull { it.getVersionName() == PokeFaction.NOM_VERSION }

    fun estPokeFaction(version: Version): Boolean = version.getVersionName() == PokeFaction.NOM_VERSION

    /** Mémoire donnée au jeu selon l'appareil (Mo). */
    fun memoireConseillee(context: Context): Int {
        val totalMo = (getTotalMemory(context) / 1048576L).toInt()
        val voulu = when {
            PokeFaction.estThor -> if (totalMo >= 14_000) 7168 else 6144
            totalMo >= 14_000 -> 6144
            totalMo >= 10_500 -> 5120
            totalMo >= 7_000 -> 3584
            else -> 3072
        }
        return min(voulu, getMaxMemoryForSettings(context))
    }

    /** Étapes complètes de la première installation (affichées par le launcher, comme une installation normale). */
    suspend fun etapes(context: Context, scope: CoroutineScope): List<TaskFlowExecutor.TaskPhase> {
        val pack = PackPokeFaction.packAndroid()
        val instance = PackPokeFaction.instance(pack.instance)
        val fabric = runCatching { FabricVersions.fetchFabricLoaderList(instance.minecraft) }.getOrNull()
            ?.firstOrNull { it.version == instance.fabric }
            ?: FabricVersion(inherit = instance.minecraft, version = instance.fabric, stable = true)
        val info = GameDownloadInfo(
            gameVersion = instance.minecraft,
            customVersionName = PokeFaction.NOM_VERSION,
            fabric = fabric
        )
        val jeu = GameInstaller(context, info, scope).getTaskPhase(createIsolation = true)
        val finition = buildPhase {
            addTask(title = androidText("Réglages PokéFaction"), dispatcher = Dispatchers.IO) { _ ->
                configurerVersion(context)
                PokeFactionStockage.fabricInstalle = instance.fabric
            }
            addTask(title = androidText("Mods et packs PokéFaction"), dispatcher = Dispatchers.IO) { task ->
                PackPokeFaction.synchroniser(dossierVersion(), task)
            }
        }
        return jeu + finition
    }

    /** Réglages de la version PokeFaction (seulement ce que le joueur n'a pas déjà choisi lui-même). */
    fun configurerVersion(context: Context) {
        val config = VersionConfig.parseConfig(dossierVersion())
        config.isolationType = SettingState.ENABLE
        if (config.renderer.isBlank()) config.renderer = PokeFaction.RENDU_MOBILEGLUES
        if (config.serverIp.isBlank()) config.serverIp = PokeFaction.SERVEUR
        if (config.ramAllocation < 256) config.ramAllocation = memoireConseillee(context)
        if (config.jvmArgs.isBlank()) config.jvmArgs = PokeFaction.ARGUMENTS_JAVA
        if (config.versionSummary.isBlank()) config.versionSummary = "PokéFaction"
        config.save()
        Logger.info(TAG, "Version PokeFaction réglée : mémoire ${config.ramAllocation} Mo, rendu ${config.renderer}")
    }

    /**
     * Juste avant de lancer le jeu (appelé par le lancement du launcher) : maintenance, pack à jour, ticket.
     * Sans internet, le jeu se lance quand même (mais le serveur refusera sans ticket valable).
     */
    suspend fun avantLancement(context: Context, version: Version, compte: Account, message: (String) -> Unit, avance: com.movtery.zalithlauncher.coroutine.Task?) {
        val config = PokeFactionApi.config(forcer = true)
        if (config.maintenance) throw PokeFactionException(config.messageMaintenance + "\nRéessaie dans quelques minutes.")

        message("Mise à jour de PokéFaction…")
        PackPokeFaction.synchroniser(version.getGameDir(), avance)

        message("Connexion au compte PokéFaction…")
        val ticket = PokeFactionComptes.ticket(compte)
        if (!ticket.pseudo.equals(compte.username, ignoreCase = true) && ticket.pseudo.isNotBlank()) {
            throw PokeFactionException("Ce compte du launcher (${compte.username}) ne correspond pas au compte PokéFaction (${ticket.pseudo}). Reconnecte-toi.")
        }
        val pf = File(version.getGameDir(), "pokefaction").apply { mkdirs() }
        val contenu = JsonObject().apply {
            addProperty("pseudo", ticket.pseudo.ifBlank { compte.username })
            addProperty("ticket", ticket.ticket)
            add("serveurs", com.google.gson.JsonArray().apply { PokeFaction.SERVEURS_TICKET.forEach { add(it) } })
        }
        File(pf, "ticket.json").writeText(contenu.toString())
        Logger.info(TAG, "Ticket PokéFaction écrit pour ${compte.username}")
    }
}
