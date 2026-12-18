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
import android.content.SharedPreferences
import androidx.core.content.edit
import com.movtery.zalithlauncher.context.GlobalContext

/**
 * Petites données de PokéFaction Mobile, dans le stockage privé de l'appli (jamais sur la carte SD) :
 * jetons de session des comptes PokéFaction (par compte du launcher), dernière config lue, état de l'installation.
 */
object PokeFactionStockage {
    private val prefs: SharedPreferences
        get() = GlobalContext.getSharedPreferences("pokefaction", Context.MODE_PRIVATE)

    var configEnCache: String?
        get() = prefs.getString("config", null)
        set(v) = prefs.edit { putString("config", v) }

    var packAndroidEnCache: String?
        get() = prefs.getString("pack_android", null)
        set(v) = prefs.edit { putString("pack_android", v) }

    /** Session PokéFaction liée à un compte du launcher (Account.uniqueUUID). */
    fun session(compte: String): String? = prefs.getString("session_$compte", null)

    fun type(compte: String): String? = prefs.getString("type_$compte", null)

    fun enregistrerSession(compte: String, session: String, type: String) = prefs.edit {
        putString("session_$compte", session)
        putString("type_$compte", type)
    }

    fun oublierSession(compte: String) = prefs.edit {
        remove("session_$compte")
        remove("type_$compte")
    }

    /** Premier lancement fait (réglages de départ écrits) pour ce dossier de jeu. */
    var reglagesDeDepartFaits: Boolean
        get() = prefs.getBoolean("reglages_depart", false)
        set(v) = prefs.edit { putBoolean("reglages_depart", v) }

    /** Version de Fabric installée dans la version PokeFaction (pour savoir s'il faut la refaire). */
    var fabricInstalle: String?
        get() = prefs.getString("fabric_installe", null)
        set(v) = prefs.edit { putString("fabric_installe", v) }

    /** Dernière recherche d'une nouvelle version de l'appli (ms) : à jour, ou « Plus tard ». */
    var derniereVerifAppli: Long
        get() = prefs.getLong("derniere_verif_appli", 0L)
        set(v) = prefs.edit { putLong("derniere_verif_appli", v) }

    /** Dernière vérification complète des fichiers réussie (ms). */
    var derniereSynchro: Long
        get() = prefs.getLong("derniere_synchro", 0L)
        set(v) = prefs.edit { putLong("derniere_synchro", v) }
}
