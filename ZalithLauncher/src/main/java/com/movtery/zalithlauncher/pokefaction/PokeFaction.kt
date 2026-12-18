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

import com.movtery.zalithlauncher.BuildKeys

/**
 * Réglages fixes de PokéFaction Mobile.
 * Tout ce qui peut changer sans nouvelle APK (liste des mods, version de Fabric, maintenance…) est lu en ligne,
 * dans le même dépôt que le launcher PC (kogareyli/pokefaction-launcher, dossier web/).
 */
object PokeFaction {
    /** Nom de la version installée (dossier versions/PokeFaction, isolée : mods, réglages et mondes à part). */
    const val NOM_VERSION = "PokeFaction"

    /** Adresse du serveur, rejointe directement au lancement du jeu. */
    const val SERVEUR = "play.pokefaction.com"

    /** Adresses à qui le mod PokéFaction a le droit de donner le ticket de connexion. */
    val SERVEURS_TICKET = listOf(
        "play.pokefaction.com", "pokefaction.com", "www.pokefaction.com",
        "xn--pokfaction-d7a.com", "play.xn--pokfaction-d7a.com"
    )

    /** Fichiers en ligne du launcher PC (lus en direct sur la branche main). */
    const val DEPOT_WEB = "https://raw.githubusercontent.com/kogareyli/pokefaction-launcher/main/web"
    const val URL_CONFIG = "$DEPOT_WEB/config"
    const val URL_INSTANCES = "$DEPOT_WEB/instances"

    /** Liste propre à Android (mods retirés, packs actifs…). Si elle n'est pas en ligne : copie intégrée à l'APK. */
    const val URL_PACK_ANDROID = "$DEPOT_WEB/android/pack-android.json"
    const val PACK_ANDROID_INTEGRE = "pokefaction/pack-android.json"

    const val SITE = "https://www.xn--pokfaction-d7a.com"
    const val SITE_AFFICHE = "pokefaction.com"
    const val PAGE_MOT_DE_PASSE = "$SITE/mot-de-passe-oublie"

    /** Valeurs de secours si web/instances est injoignable. */
    const val MINECRAFT = "1.21.1"
    const val FABRIC = "0.18.4"

    /** Rendu le plus rapide pour Minecraft 1.17+ sur Android (OpenGL 4 sur GLES 3.2). */
    const val RENDU_MOBILEGLUES = "acaf8100-bbaf-4d68-b30d-38bf42fcd640"

    /** APK console (AYN Thor) : plus de mémoire, distance 8, manette. */
    val estThor: Boolean get() = BuildKeys.PF_CIBLE == "thor"

    /** Arguments Java ajoutés au jeu (même idée que le launcher PC). */
    const val ARGUMENTS_JAVA = "-XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:G1HeapRegionSize=16M " +
            "-Dmodernfix.config.mixin.perf.dynamic_resources=true -Dsodium.checks.issue2561=false"
}
