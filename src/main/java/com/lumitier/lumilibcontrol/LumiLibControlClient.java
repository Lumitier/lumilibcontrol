package com.lumitier.lumilibcontrol;

import com.lumitier.lumilib.api.LumiCatalog;
import com.lumitier.lumilib.api.LumiLibApi;
import com.lumitier.lumilib.api.LumiMod;
import com.lumitier.lumilib.api.SettingsPage;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * LumiLibControl: das Verwaltungsmenue fuer LumiLibControlPlugin.
 *
 * ARBEITSTEILUNG: LumiLib empfaengt die Regeln des Servers und schaltet die
 * Mods ab - das tut es fuer jeden Spieler. Diese Mod ist nur das Werkzeug
 * fuer die, die die Regeln aendern duerfen: ein Eintrag im Hub mit einem
 * Schalter pro Mod. Umlegen schickt eine Bitte an den Server; der prueft
 * die Berechtigung SELBST, speichert und verteilt an alle.
 *
 * DER SCHALTER ZEIGT IMMER DEN STAND DES SERVERS, nicht den Wunsch. Er
 * springt erst um, wenn die Antwort da ist. Sonst stuende ein Schalter auf
 * "aus", den der Server abgelehnt hat.
 */
@net.neoforged.fml.common.Mod(value = "lumilibcontrol", dist = net.neoforged.api.distmarker.Dist.CLIENT)
public final class LumiLibControlClient {

	public static final String MOD_ID = "lumilibcontrol";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/** Muss mit SET_CHANNEL im Plugin uebereinstimmen. */
	public static final Identifier SET_CHANNEL = Identifier.fromNamespaceAndPath("lumilib", "control_set");

	/** Fassung des Formats, wie im Plugin. */
	private static final int PROTOCOL = 1;
	private static final int MAX_ID = 64;

	/** Bitte an den Server, eine Mod zu erlauben oder abzuschalten. */
	public record SetPayload(String modId, boolean allow) implements CustomPacketPayload {

		public static final CustomPacketPayload.Type<SetPayload> ID = new CustomPacketPayload.Type<>(SET_CHANNEL);

		public static final StreamCodec<FriendlyByteBuf, SetPayload> CODEC =
			CustomPacketPayload.codec(SetPayload::write, SetPayload::read);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return ID;
		}

		private void write(FriendlyByteBuf buf) {
			buf.writeVarInt(PROTOCOL);
			buf.writeUtf(this.modId, MAX_ID);
			buf.writeBoolean(this.allow);
		}

		/** Nur der Vollstaendigkeit halber - der Client empfaengt das nie. */
		private static SetPayload read(FriendlyByteBuf buf) {
			buf.readVarInt();
			return new SetPayload(buf.readUtf(MAX_ID), buf.readBoolean());
		}
	}

	public LumiLibControlClient(net.neoforged.bus.api.IEventBus modBus, net.neoforged.fml.ModContainer container) {
		// Nur senden, nie empfangen. optional(): Der Server (Paper-Plugin)
		// muss den Kanal nicht kennen, die Verbindung klappt trotzdem.
		modBus.addListener((net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent event) ->
			event.registrar("1").optional().playToServer(SetPayload.ID, SetPayload.CODEC, (payload, ctx) -> {}));

				String version = com.lumitier.lumilib.Platform.version(MOD_ID).orElse("");
		String summary = com.lumitier.lumilib.Platform.description(MOD_ID).orElse("");

		LumiLibApi.register(new LumiMod(
			MOD_ID,
			Component.literal("LumiLibControl"),
			version,
			Component.literal(summary),
			// Icon liest LumiLib aus dem Jar.
			null,
			// Kein eigener Bildschirm - alles steht im Hub.
			null,
			LumiLibControlClient::page));
	}

	/**
	 * Die Seite im Hub - je nach Lage eine von drei.
	 *
	 * Der Hub baut sie neu, sobald der Server neue Regeln schickt. Wer also
	 * die Seite offen hat, waehrend ein anderer Admin etwas aendert, sieht
	 * es sofort.
	 */
	private static SettingsPage page() {
		SettingsPage.Builder b = SettingsPage.builder(MOD_ID);

		// 1. Kein Plugin auf dem Server, Einzelspieler oder Hauptmenue.
		//    Massgeblich ist allein, ob Regeln vom Plugin angekommen sind.
		//    NICHT canSend(): Das weiss nur, welche Kanaele der Server beim
		//    Betreten gemeldet hat - wird das Plugin danach (neu) geladen,
		//    stuende hier "kein Plugin", obwohl es laeuft.
		if (!LumiLibApi.isServerControlled()) {
			b.section("status").note("not_controlled");
			return b.build();
		}

		Map<String, Boolean> rules = LumiLibApi.serverRules();

		// 2. Plugin da, aber keine Berechtigung: nur ansehen.
		if (!LumiLibApi.canControlServer()) {
			b.section("status").warning("no_permission");
			b.section("mods");
			for (Map.Entry<String, Boolean> e : rules.entrySet()) {
				boolean on = e.getValue();
				b.row(new SettingsPage.Note(
					Component.literal(name(e.getKey())),
					Component.translatable(on ? "lumilibcontrol.state.allowed" : "lumilibcontrol.state.disabled"),
					!on));
			}
			return b.build();
		}

		// 3. Admin: ein Schalter pro Mod.
		b.section("mods");
		for (String id : rules.keySet()) {
			b.row(new SettingsPage.Toggle(
				Component.literal(name(id)),
				null,
				// Immer der Stand des Servers - siehe Klassenkommentar.
				() -> LumiLibApi.serverRules().getOrDefault(id, true),
				allow -> send(id, allow)));
		}
		b.note("applies_to_everyone");
		return b.build();
	}

	private static void send(String modId, boolean allow) {
		try {
			net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(new SetPayload(modId, allow));
		} catch (IllegalStateException e) {
			// Gerade nicht verbunden - dann gibt es auch nichts zu aendern.
			LOGGER.debug("[LumiLibControl] Not connected, change not sent.");
		}
	}

	/** Anzeigename aus LumiLibs Katalog, sonst die Kennung. */
	private static String name(String modId) {
		for (LumiCatalog.Entry e : LumiCatalog.KNOWN) {
			if (e.modId().equals(modId)) {
				return e.name();
			}
		}
		return modId;
	}
}
