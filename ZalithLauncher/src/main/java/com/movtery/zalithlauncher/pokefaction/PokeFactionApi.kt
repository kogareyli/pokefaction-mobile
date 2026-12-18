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

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.movtery.zalithlauncher.path.createOkHttpClientBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Erreur à montrer telle quelle au joueur (texte en français). */
class PokeFactionException(message: String) : Exception(message)

/**
 * Comptes PokéFaction : même API que le launcher PC (Supabase, fonctions pf_*).
 * Le serveur Minecraft est en online-mode=false : le launcher récupère un « ticket » (12 h) que le mod PokéFaction
 * présente au serveur pendant la connexion. Adresse et clé publique de l'API : lues dans web/config (comme sur PC),
 * jamais écrites dans ce code.
 */
object PokeFactionApi {
    private const val ERREUR_RESEAU =
        "Impossible de joindre le serveur des comptes PokéFaction. Vérifie ta connexion internet."
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client by lazy {
        createOkHttpClientBuilder { it.callTimeout(25, TimeUnit.SECONDS) }.build()
    }

    data class Config(
        val url: String,
        val cle: String,
        val maintenance: Boolean,
        val messageMaintenance: String
    )

    @Volatile private var config: Config? = null
    @Volatile private var configLue = 0L

    /** web/config du launcher PC (gardé 2 min ; copie locale si internet coupe). */
    suspend fun config(forcer: Boolean = false): Config = withContext(Dispatchers.IO) {
        val enMemoire = config
        if (!forcer && enMemoire != null && System.currentTimeMillis() - configLue < 120_000) return@withContext enMemoire
        val texte = runCatching { lireTexte("${PokeFaction.URL_CONFIG}?t=${System.currentTimeMillis()}") }
            .onSuccess { PokeFactionStockage.configEnCache = it }
            .getOrNull() ?: PokeFactionStockage.configEnCache ?: throw PokeFactionException(ERREUR_RESEAU)
        val o = JsonParser.parseString(texte).asJsonObject
        val api = o.getAsJsonObject("pokefaction_api") ?: throw PokeFactionException("Configuration PokéFaction incomplète.")
        val fin = o.texte("maintenance_fin")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        // Comme le launcher PC : la maintenance s'arrête toute seule 20 min après l'heure de fin prévue
        val maintenance = o.get("maintenance")?.takeIf { it.isJsonPrimitive }?.asBoolean == true &&
                (fin == null || System.currentTimeMillis() <= fin + 20 * 60_000)
        Config(
            url = api.texte("url")!!.trimEnd('/'),
            cle = api.texte("cle")!!,
            maintenance = maintenance,
            messageMaintenance = o.texte("maintenance_message") ?: "Le serveur est en maintenance."
        ).also { config = it; configLue = System.currentTimeMillis() }
    }

    fun lireTexte(url: String): String {
        val req = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} : $url")
            return r.body.string()
        }
    }

    private suspend fun appel(url: String, corps: JsonObject): JsonElement? = withContext(Dispatchers.IO) {
        val c = config()
        val req = Request.Builder().url(url)
            .header("apikey", c.cle)
            .apply { if (c.cle.startsWith("eyJ")) header("Authorization", "Bearer ${c.cle}") }
            .post(corps.toString().toRequestBody(JSON))
            .build()
        val (code, texte) = try {
            client.newCall(req).execute().use { r -> r.code to r.body.string() }
        } catch (_: IOException) {
            throw PokeFactionException(ERREUR_RESEAU)
        }
        val json = runCatching { if (texte.isBlank()) null else JsonParser.parseString(texte) }.getOrNull()
        val obj = json?.takeIf { it.isJsonObject }?.asJsonObject
        if (code !in 200..299) {
            throw PokeFactionException(obj?.texte("erreur") ?: obj?.texte("message") ?: "Erreur du serveur des comptes ($code).")
        }
        obj?.texte("erreur")?.let { throw PokeFactionException(it) }
        json
    }

    private suspend fun rpc(fonction: String, vararg args: Pair<String, String>): JsonElement? {
        val corps = JsonObject().apply { args.forEach { (k, v) -> addProperty(k, v) } }
        return appel("${config().url}/rest/v1/rpc/$fonction", corps)
    }

    /** Réponse de connexion / inscription : jeton de session (90 jours côté API), pseudo exact, type de compte. */
    data class Session(val session: String, val pseudo: String, val type: String)

    data class Ticket(val ticket: String, val pseudo: String)

    private fun JsonElement?.enSession(): Session {
        val o = this?.takeIf { it.isJsonObject }?.asJsonObject ?: throw PokeFactionException("Réponse inattendue du serveur des comptes.")
        return Session(
            session = o.texte("session") ?: throw PokeFactionException("Réponse inattendue du serveur des comptes."),
            pseudo = o.texte("pseudo") ?: "",
            type = o.texte("type") ?: "pokefaction"
        )
    }

    suspend fun connexion(pseudo: String, motDePasse: String): Session =
        rpc("pf_connexion", "p_pseudo" to pseudo, "p_mot_de_passe" to motDePasse).enSession()

    suspend fun inscription(pseudo: String, motDePasse: String): Session =
        rpc("pf_inscription", "p_pseudo" to pseudo, "p_mot_de_passe" to motDePasse).enSession()

    suspend fun ticket(session: String): Ticket {
        val o = rpc("pf_ticket", "p_session" to session)?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw PokeFactionException("Réponse inattendue du serveur des comptes.")
        return Ticket(o.texte("ticket") ?: throw PokeFactionException("Ticket de connexion absent."), o.texte("pseudo") ?: "")
    }

    suspend fun deconnexion(session: String) {
        runCatching { rpc("pf_deconnexion", "p_session" to session) }
    }

    /**
     * Compte Microsoft → compte PokéFaction (comme sur PC) : on « rejoint » Mojang avec un défi aléatoire, puis
     * l'API demande à Mojang si c'est vrai. Le jeton Microsoft ne quitte jamais l'appareil.
     */
    suspend fun microsoft(pseudo: String, uuidSansTirets: String, jetonMinecraft: String): Session = withContext(Dispatchers.IO) {
        val defi = ByteArray(20).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val corps = JsonObject().apply {
            addProperty("accessToken", jetonMinecraft)
            addProperty("selectedProfile", uuidSansTirets)
            addProperty("serverId", defi)
        }
        val req = Request.Builder().url("https://sessionserver.mojang.com/session/minecraft/join")
            .post(corps.toString().toRequestBody(JSON)).build()
        val code = try {
            client.newCall(req).execute().use { it.code }
        } catch (_: IOException) {
            throw PokeFactionException("Impossible de joindre les serveurs de Mojang. Vérifie ta connexion internet.")
        }
        if (code != 204) throw PokeFactionException("Mojang a refusé la connexion Microsoft. Reconnecte-toi avec Microsoft.")
        val args = JsonObject().apply { addProperty("pseudo", pseudo); addProperty("defi", defi) }
        appel("${config().url}/functions/v1/connexion-microsoft", args).enSession()
    }

    private fun JsonObject.texte(cle: String): String? =
        get(cle)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
}
