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

import com.movtery.zalithlauncher.game.account.Account
import com.movtery.zalithlauncher.game.account.AccountType
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.account.isLocalAccount
import com.movtery.zalithlauncher.game.account.isMicrosoftAccount
import com.movtery.zalithlauncher.utils.logging.Logger
import kotlinx.coroutines.flow.first

private const val TAG = "PokeFactionComptes"

/**
 * Lien entre les comptes du launcher (Zalith) et les comptes PokéFaction.
 * Un compte PokéFaction (pseudo + mot de passe) devient un compte « local » du launcher au même pseudo : le serveur
 * est en online-mode=false, c'est le ticket PokéFaction qui prouve que c'est bien le joueur.
 */
object PokeFactionComptes {
    private val PSEUDO = Regex("^[A-Za-z0-9_]{3,16}$")

    fun verifierSaisie(pseudo: String, motDePasse: String, motDePasse2: String?, inscription: Boolean): String? = when {
        !PSEUDO.matches(pseudo) -> "Pseudo invalide : 3 à 16 caractères, lettres, chiffres et _ seulement."
        motDePasse.length < 6 -> "Mot de passe trop court : 6 caractères minimum."
        inscription && motDePasse != motDePasse2 -> "Les deux mots de passe ne sont pas pareils."
        else -> null
    }

    /** Connexion (ou création) du compte PokéFaction, puis compte du launcher au même pseudo, choisi comme compte actuel. */
    suspend fun connecter(pseudo: String, motDePasse: String, inscription: Boolean): Account {
        val s = if (inscription) PokeFactionApi.inscription(pseudo, motDePasse) else PokeFactionApi.connexion(pseudo, motDePasse)
        val nom = s.pseudo.ifBlank { pseudo }
        val existant = AccountsManager.accountsFlow.value.firstOrNull {
            it.isLocalAccount() && it.username.equals(nom, ignoreCase = true)
        }
        val compte = (existant ?: Account(username = nom, accountType = AccountType.LOCAL.tag)).also {
            it.username = nom // garde la casse exacte du compte PokéFaction (le serveur la compare)
        }
        PokeFactionStockage.enregistrerSession(compte.uniqueUUID, s.session, s.type)
        AccountsManager.suspendSaveAccount(compte) // l'enregistre aussi comme compte actuel
        Logger.info(TAG, "Compte PokéFaction connecté : $nom")
        return compte
    }

    /** Le compte du launcher a-t-il une session PokéFaction ? (les comptes Microsoft en obtiennent une au lancement) */
    fun estConnecte(compte: Account?): Boolean =
        compte != null && (PokeFactionStockage.session(compte.uniqueUUID) != null || compte.isMicrosoftAccount())

    suspend fun deconnecter(compte: Account) {
        PokeFactionStockage.session(compte.uniqueUUID)?.let { PokeFactionApi.deconnexion(it) }
        PokeFactionStockage.oublierSession(compte.uniqueUUID)
        AccountsManager.deleteAccount(compte)
    }

    /**
     * Ticket de connexion (12 h) pour ce compte. Un compte Microsoft obtient d'abord sa session PokéFaction auprès de
     * Mojang (comme sur PC). Session expirée : elle est oubliée et le joueur doit se reconnecter.
     */
    suspend fun ticket(compte: Account): PokeFactionApi.Ticket {
        if (compte.isMicrosoftAccount()) {
            runCatching {
                PokeFactionApi.microsoft(compte.username, compte.profileId.replace("-", ""), compte.accessToken)
            }.onSuccess { s ->
                PokeFactionStockage.enregistrerSession(compte.uniqueUUID, s.session, s.type)
            }.onFailure { e ->
                Logger.warning(TAG, "Vérification Microsoft impossible, session gardée : ${e.message}")
            }
        }
        val session = PokeFactionStockage.session(compte.uniqueUUID)
            ?: throw PokeFactionException("Connecte-toi à ton compte PokéFaction (bouton « Compte PokéFaction »).")
        return try {
            PokeFactionApi.ticket(session)
        } catch (e: PokeFactionException) {
            if (e.message?.startsWith("Session expirée") == true) PokeFactionStockage.oublierSession(compte.uniqueUUID)
            throw e
        }
    }

    suspend fun compteActuel(): Account? = AccountsManager.currentAccountFlow.first()
}
