package obro1961.chatpatches;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import joptsimple.internal.Strings;
import obro1961.chatpatches.compat.LoaderPlatform;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.Util;
import obro1961.chatpatches.config.Config;
import obro1961.chatpatches.mixin.security.ClickEvent$ActionMixin;
import obro1961.chatpatches.util.ChatUtil;
import obro1961.chatpatches.util.TextUtil;
import obro1961.chatpatches.util.VersionUtil;
import org.apache.commons.lang3.StringEscapeUtils;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static obro1961.chatpatches.ChatPatches.*;

//? if >=26.1 {
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
//?}

/**
 * Represents the chat log file in the run directory located at {@link #PATH}.
 * Contains methods for serializing, deserializing, accessing, modifying, and
 * backing up the messages and history stored within.
 */
public class ChatLog {
	/** Tracks asynchronous loading and client-thread restoration of the chat log. */
	public enum RestoreState {
		/** The chat log has not been initialized during this session. */
		INIT,
		/** The saved chat log is being deserialized on an I/O worker thread. */
		LOADING,
		/** Saved messages and sent-message history are being restored on the client thread. */
		RESTORING,
		/** Live messages captured during loading are being replayed on the client thread. */
		DRAINING,
		/** Initial restoration is finished and messages should be processed normally. */
		DONE
	}

	private record PendingMessage(
		Component component,
		MessageSignature signature,
		ChatUtil.MessageData messageData,
		/*? if <=1.20.4 {*//*int addedTime,*//*?}*/
		/*? if >=26.1 {*/GuiMessageSource source,/*?}*/
		GuiMessageTag tag
		/*? if <=1.20.4 {*//*, boolean refreshing*//*?}*/
	) {}

    /**
     * Serializes as a {@link Pair} to avoid needing a dedicated class.
	 * {@link #messages} are first and {@link #history} is second, and the native
	 * list is mapped to a {@linkplain ChatLog#newSyncedObjectList(List) synchronized
	 * mutable object list}. Uses the {@linkplain TextUtil#UNSAFE_CODEC unsafe codec}
	 * to ensure all messages can be serialized.
	 *
	 * @see ClickEvent$ActionMixin#allowConditionalSerialization(boolean)
     */
    public static final Codec<Pair<ObjectList<Component>, ObjectList<String>>> CODEC = Codec.pair(
		TextUtil.UNSAFE_CODEC
			.listOf()
			.xmap(ChatLog::newSyncedObjectList, Function.identity()) // makes the lists synchronized and mutable
			.fieldOf("messages") // with a default value, errors are silently ignored
			.codec(),
		Codec.STRING
			.listOf()
			.xmap(ChatLog::newSyncedObjectList, Function.identity()) // makes the lists synchronized and mutable
			.fieldOf("history") // with a default value, errors are silently ignored
			.codec()
	);
    public static final Path PATH = LoaderPlatform.gameDir().resolve("logs").resolve("chatlog.json");
	// idea: if i keep the option to not reject all delete message packets, add a new indicator red ATTEMPTED_DELETION OR custom MODIFIED for when that happens
    public static final GuiMessageTag RESTORED_INDICATOR = new GuiMessageTag(0x382FB5, /*not realistically doable rn*/ null, Component.translatable("text.chatpatches.restored"), "Restored");

    private static final int DEFAULT_SIZE = 100;
	private static final int IO_THRESHOLD_SUGGESTION = 1000;
	@Language("json")
	private static final String EMPTY_JSON = "{\"messages\":[],\"history\":[]}";
	/**
	 * Convenience object that's also used for determining if the chat log has
	 * been deserialized yet.
	 */
	private static final ObjectList<?> EMPTY_LIST = newSyncedObjectList(null);

	private static Minecraft mc() { return Minecraft.getInstance(); }

	private static final ObjectArrayFIFOQueue<PendingMessage> pendingMessages = new ObjectArrayFIFOQueue<>();
	private static volatile RestoreState restoreState = RestoreState.INIT;
    private static int lastHistoryCount = -1, lastMessageCount = -1;
    private static int ticksUntilSave = config.chatlogSaveInterval * SharedConstants.TICKS_PER_MINUTE;

    @SuppressWarnings("unchecked")
	private static ObjectList<Component> messages = (ObjectList<Component>) EMPTY_LIST;
    @SuppressWarnings("unchecked")
    private static ObjectList<String> history = (ObjectList<String>) EMPTY_LIST;

    /**
     * @return If {@code source} is null, returns a new synchronized object
     * array list; otherwise returns a synchronized view of the given list.
     */
    static <T> ObjectList<T> newSyncedObjectList(@Nullable List<T> source) {
        return ObjectLists.synchronize( source == null ? new ObjectArrayList<>(DEFAULT_SIZE) : new ObjectArrayList<>(source) );
    }


    public static boolean isRestoring() { return restoreState == RestoreState.RESTORING; }
    public static boolean isLoading() { return restoreState == RestoreState.LOADING; }
	public static boolean isWorking() { return restoreState != RestoreState.INIT && restoreState != RestoreState.DONE; }

	/**
	 * Captures an incoming message before the asynchronous chat log load can
	 * replace the in-memory message list. Called only from the client thread.
	 *
	 * @return {@code true} when the original addMessage call should be cancelled.
	 */
	public static boolean queueMessage(
		Component component,
		MessageSignature signature,
		/*? if <=1.20.4 {*//*int addedTime,*//*?}*/
		/*? if >=26.1 {*/GuiMessageSource source,/*?}*/
		GuiMessageTag tag
		/*? if <=1.20.4 {*//*, boolean refreshing*//*?}*/
	) {
		if(!isLoading() || RESTORED_INDICATOR.equals(tag)) {
			return false;
		}

		pendingMessages.enqueue(new PendingMessage(
			component,
			signature,
			ChatUtil.messageData,
			/*? if <=1.20.4 {*//*addedTime,*//*?}*/
			/*? if >=26.1 {*/source,/*?}*/
			tag
			/*? if <=1.20.4 {*//*, refreshing*//*?}*/
		));
		ChatUtil.messageData = ChatUtil.NIL_MESSAGE_DATA;
		if(pendingMessages.size() == 1) {
			LOGGER.info("Queuing live chat messages until chat history is restored");
		}
		return true;
	}

    public static void addMessage(Component message) {
		if(isRestoring()) {
			return;
		}

        enforceLimits();
        messages.add(message);
    }
    public static void addHistory(String sentMessage) {
		if(isRestoring()) {
			return;
		}

        enforceLimits();
        history.add(sentMessage);
    }

	public static void removeMessage(Component message) {
		boolean changed = true;
		try {
			changed = messages.remove(message);
		} catch(IndexOutOfBoundsException e) {
			logReportMsg(e);
		}

		if(!changed) {
			LOGGER.warn("Couldn't find message '{}' to remove", message.getString());
		}
	}
	/*public static void removeHistory(String sentHistory) {
		boolean changed = true;
		try {
			changed = history.remove(sentHistory);
		} catch(IndexOutOfBoundsException e) {
			logReportMsg(e);
		}

		if(!changed) {
			LOGGER.warn("Couldn't find sent message '{}' to remove", sentHistory);
		}
	}*/ // commented out bc currently unused but here for continuity

    public static void clearMessages() { messages.clear(); }
    public static void clearHistory() { history.clear(); }

    public static int messageCount() { return messages.size(); }
    public static int historyCount() { return history.size(); }

    /**
     * Ensures both {@link #messages} and {@link #history} are
     * not larger than {@link Config#chatMaxMessages}. If they
     * are, removes the oldest messages (from {@code 0} inclusive
     * to <code>list.size() - {@link Config#chatMaxMessages}</code>
     * exclusive).
     *
     * @implNote The chat log system has the oldest messages at 0,
     * but vanilla has the newest at 0. I would switch them to be in
     * the same order, but it would break existing chat logs and is
	 * therefore not worth the hassle.
     */
    private static void enforceLimits() {
        if(messageCount() > config.chatMaxMessages) {
			messages.removeElements(0, messageCount() - config.chatMaxMessages);
		}

        if(historyCount() > config.chatMaxMessages) {
			history.removeElements(0, historyCount() - config.chatMaxMessages);
		}
    }

    private static void updateMessagesLogged() {
        lastMessageCount = messageCount();
        lastHistoryCount = historyCount();
    }

	/**
     * Deserializes the chat log from {@link #PATH}.
     *
     * @apiNote Should be executed on an {@linkplain
     * Util#ioPool() I/O worker thread} to avoid freezing
     * the render thread. Must be done by the caller to ensure {@link
     * #restore()} can run sequentially, if necessary.
     *
     * @implNote
     * <ol>
     *   <li>Initializes {@code rawJson} to {@link #EMPTY_JSON}</li>
     *   <li>Checks if {@link #PATH} exists</li>
     *   <li>If it does, parses the file at {@link #PATH} and loads it
     *   into {@code rawJson}</li>
     *   <li>If that throws an error, tries to parse one more time
     *   using the {@linkplain Charset#defaultCharset() default charset},
     *   otherwise resets {@code rawJson}</li>
     *   <li>If {@code rawJson} equals {@link #EMPTY_JSON}, loads empty
     *   copies of {@link #messages} and {@link #history} to avoid
     *   unnecessary parsing</li>
     *   <li>Otherwise, uses {@link #CODEC} to parse {@code rawJson},
     *   {@linkplain ChatPatches#logReportMsg(Throwable) logging an error}
     *   and using empty lists if something went wrong</li>
     *   <li>Removes any overflowing messages</li>
     *   <li>If any errors were thrown, logs the issue and backs up the
     *   broken file, loading empty lists</li>
     *   <li>Logs a message noting how many entries were loaded and how
     *   long it took</li>
     * </ol>
     */
    public static void deserialize() {
        String rawJson = EMPTY_JSON;

        long start = System.currentTimeMillis();
        LOGGER.info("Reading...");

        if(Files.exists(PATH)) {
			try {
                rawJson = Files.readString(PATH); // chat log is always encoded with UTF-8
			} catch(MalformedInputException notUTF8) {
                Charset def = Charset.defaultCharset();
                LOGGER.warn("File encoding was '{}', not UTF-8. Complex text characters may have been corrupted!", def.name());

                try {
                    rawJson = Files.readString(PATH, def); // maybe it's using the default encoding
				} catch(IOException e) {
                    LOGGER.error("Couldn't parse '{}' in UTF-8 or '{}', generating a new one:", PATH, def.name(), e);
                    rawJson = EMPTY_JSON;
                    pushErrorToast("Chat log encoding error", "Expected UTF-8 or '%s'".formatted(def.name()));
                    backup();
                }
            } catch(IOException e) {
                LOGGER.error("Something went wrong accessing '{}':", PATH, e);
                rawJson = EMPTY_JSON;
                pushErrorToast("Chat log I/O error", e.getLocalizedMessage());
                backup();
            }
        }


        try {
            if(rawJson.equals(EMPTY_JSON)) {
                messages = newSyncedObjectList(null);
                history = newSyncedObjectList(null);
            } else {
				var ops = VersionUtil.backedJsonOps(); // on a separate line for clearer debugging
                var json = GsonHelper.parse(rawJson);
                var parsed = CODEC.parse(ops, json);
                Pair<ObjectList<Component>, ObjectList<String>> deserializedPair;
                if (parsed.result().isPresent()) {
                    deserializedPair = parsed.result().get();
                } else {
                    deserializedPair = parseLenient(ops, json);
                }

				//~ !j21_get_first
                messages = deserializedPair.getFirst();
                history = deserializedPair.getSecond();
				//~ j21_get_first
            }

            enforceLimits();
            updateMessagesLogged();

			LOGGER.info("Parsed {} messages and {} sent messages!", lastMessageCount, lastHistoryCount);
        } catch(RuntimeException e) {
            LOGGER.error("An unexpected error occurred while trying to parse '{}', backing it up and generating a new one:", PATH, e);
            pushErrorToast("Chat log deserialization error", e.getLocalizedMessage());
            backup();

            messages = newSyncedObjectList(null);
            history = newSyncedObjectList(null);
        }
		ChatPatches.logDuration(start, IO_THRESHOLD_SUGGESTION);
    }

	@SuppressWarnings("deprecation") // if an alternative is found, i'll gladly use it
	private static String escapeAndSurround(String str) {
		return Strings.surround(StringEscapeUtils.escapeJava(str), '"', '"');
	}

	private static Pair<ObjectList<Component>, ObjectList<String>> parseLenient(
		com.mojang.serialization.DynamicOps<JsonElement> ops,
		JsonElement root
	) {
		ObjectList<Component> parsedMsgs = newSyncedObjectList(null);
		ObjectList<String> parsedHist = newSyncedObjectList(null);
		int healed = 0;
		if (root instanceof JsonObject obj) {
			if (obj.get("messages") instanceof JsonArray arr) {
				for (JsonElement elem : arr) {
					var res = TextUtil.UNSAFE_CODEC.parse(ops, elem).result();
					if (res.isPresent()) {
						parsedMsgs.add(res.get());
					} else {
						JsonElement stripped = stripBrokenHoverEvents(elem.deepCopy());
						var retry = TextUtil.UNSAFE_CODEC.parse(ops, stripped).result();
						if (retry.isPresent()) {
							parsedMsgs.add(retry.get());
						} else {
							String fallback = extractPlainText(elem);
							if (!fallback.isEmpty()) {
								parsedMsgs.add(Component.literal(fallback));
							}
						}
						healed++;
					}
				}
			}
			if (obj.get("history") instanceof JsonArray arr) {
				for (JsonElement elem : arr) {
					if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
						parsedHist.add(elem.getAsString());
					}
				}
			}
		}
		if (healed > 0) {
			LOGGER.info("Healed {} chat log message(s) with invalid item/hover components.", healed);
		}
		return Pair.of(parsedMsgs, parsedHist);
	}

	private static JsonElement encodeLenient(
		com.mojang.serialization.DynamicOps<JsonElement> ops,
		ObjectList<Component> msgs,
		ObjectList<String> hist
	) {
		JsonObject root = new JsonObject();
		JsonArray msgArr = new JsonArray();
		int healed = 0;
		for (Component msg : msgs) {
			var res = TextUtil.UNSAFE_CODEC.encodeStart(ops, msg).result();
			if (res.isPresent()) {
				msgArr.add(res.get());
			} else {
				var plain = TextUtil.UNSAFE_CODEC.encodeStart(ops, Component.literal(msg.getString())).result();
				if (plain.isPresent()) {
					msgArr.add(plain.get());
				}
				healed++;
			}
		}
		JsonArray histArr = new JsonArray();
		for (String h : hist) {
			histArr.add(h);
		}
		root.add("messages", msgArr);
		root.add("history", histArr);
		if (healed > 0) {
			LOGGER.info("Sanitized {} chat log message(s) with unencodable components while saving.", healed);
		}
		return root;
	}

	private static JsonElement stripBrokenHoverEvents(JsonElement elem) {
		if (elem instanceof JsonObject obj) {
			obj.remove("hover_event");
			obj.remove("hoverEvent");
			for (var entry : obj.entrySet()) {
				stripBrokenHoverEvents(entry.getValue());
			}
		} else if (elem instanceof JsonArray arr) {
			for (JsonElement child : arr) {
				stripBrokenHoverEvents(child);
			}
		}
		return elem;
	}

	private static String extractPlainText(JsonElement elem) {
		if (elem == null || elem.isJsonNull()) return "";
		if (elem.isJsonPrimitive()) return elem.getAsString();
		StringBuilder sb = new StringBuilder();
		if (elem instanceof JsonObject obj) {
			if (obj.has("text") && obj.get("text").isJsonPrimitive()) {
				sb.append(obj.get("text").getAsString());
			}
			if (obj.get("extra") instanceof JsonArray arr) {
				for (JsonElement child : arr) sb.append(extractPlainText(child));
			}
		} else if (elem instanceof JsonArray arr) {
			for (JsonElement child : arr) sb.append(extractPlainText(child));
		}
		return sb.toString();
	}

    /**
     * Saves the chat log to {@link #PATH}. Only saves if {@link Config#chatlog} is
     * true, if {@link #messages} and {@link #history} are not empty, and if there
     * are <i>new</i> messages to save. <b>Executed on an {@linkplain
     * Util#ioPool() I/O worker thread} to avoid freezing the render
     * thread.</b>
     *
     * @apiNote As of 1.20.5, also requires the player to be in-game during the saving
     * process, so the registry-synced TextCodec can be used.
     *
     * @see <a href="https://github.com/mrbuilder1961/ChatPatches/issues/180">#180</a>
     */
    public static void serialize() {
        if(!config.chatlog) {
			return;
		}
		if(messages.isEmpty() && history.isEmpty()) {
			return; // don't write empty data; it'll likely get overwritten soon
		}
        if(
			(messages.size() == lastMessageCount && lastMessageCount < config.chatMaxMessages)
			&& (history.size() == lastHistoryCount && lastHistoryCount < config.chatMaxMessages)
		) {
			return; // don't write old data (UNLESS we're at max capacity: this stops new data being silently locked in memory)
		}

		executeIoTask(() -> {
			long start = System.currentTimeMillis();
			LOGGER.info("Saving...");

			try {
				var ops = VersionUtil.backedJsonOps(); // on a separate line for clearer debugging
				DataResult<JsonElement> result = CODEC.encodeStart(ops, Pair.of(messages, history));
				JsonElement json = result.result().orElse(null);
				if (json == null) {
					json = encodeLenient(ops, messages, history);
				}
				String data = GsonHelper.toStableString(json);
				Path path = PATH;

				// always in UTF-8
				Files.writeString(path, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

				updateMessagesLogged();

				LOGGER.info("Saved {} messages and {} sent messages to '{}'!", lastMessageCount, lastHistoryCount, path);
			} catch(IOException | RuntimeException e) {
				LOGGER.error("An unexpected error occurred while trying to save:", e);
				pushErrorToast("Chat log serialization error", e.getLocalizedMessage());
			}
			ChatPatches.logDuration(start, IO_THRESHOLD_SUGGESTION);
		});
	}


    /**
     * Creates a backup of the current chat log file located at {@link #PATH} and saves
     * it as {@code chatlog_${now}.json} in the same directory as the original file.
     * If an error occurs, a warning will be logged. Doesn't modify the current chat
     * log. <b>Executed on an {@linkplain Util#ioPool() I/O worker thread}
     * to avoid freezing the render thread.</b>
     */
    public static void backup() {
		executeIoTask(() -> {
			try {
				Path backupPath = PATH.resolveSibling("chatlog_" + Util.getFilenameFormattedDateTime() + ".json");
				Files.copy(PATH, backupPath);
				LOGGER.info("Successfully backed up the current chat log to '{}'!", backupPath);
			} catch(IOException e) {
				LOGGER.warn("Couldn't backup '{}':", PATH, e);
				pushErrorToast("Chat log backup error", e.getLocalizedMessage());
			}
		});
	}

	/**
	 * @see #deserialize()
	 * @see #load(boolean)
	 */
    public static void restore() {
        if(messageCount() > 0 || historyCount() > 0) {
			/*? if >=1.21.9 {*/RenderSystem.assertOnRenderThread();/*?}*/
			ChatComponent chat = mc().gui.hud.getChat();

			history.forEach(chat::addRecentChat);
			messages.forEach(msg -> chat.addMessage(msg, null, /*? if >=26.1 {*/GuiMessageSource.SYSTEM_CLIENT,/*?}*/ RESTORED_INDICATOR));
		}

		LOGGER.info("Restored {} messages and {} history messages!", messageCount(), historyCount());
	}

	private static void finishLoading(Throwable loadFailure) {
		boolean hasSavedEntries = messageCount() > 0 || historyCount() > 0;

		try {
			if(loadFailure == null) {
				restoreState = RestoreState.RESTORING;
				restore();
				hasSavedEntries = messageCount() > 0 || historyCount() > 0;
			} else {
				LOGGER.error("Chat log loading failed; queued messages will still be replayed:", loadFailure);
			}
		} catch(RuntimeException | AssertionError e) {
			LOGGER.error("Chat log restoration failed; queued messages will still be replayed:", e);
		} finally {
			restoreState = RestoreState.DRAINING;
			try {
				if(hasSavedEntries) {
					try {
						config.sendBoundaryLine();
						hideRecentMessages();
					} catch(RuntimeException | AssertionError e) {
						LOGGER.error("Failed to finish restored chat history presentation:", e);
					}
				}

				try {
					drainPendingMessages();
				} catch(RuntimeException | AssertionError e) {
					LOGGER.error("Failed to drain queued chat messages:", e);
				}
			} finally {
				ChatUtil.messageData = ChatUtil.NIL_MESSAGE_DATA;
				restoreState = RestoreState.DONE;
			}
		}
	}

	private static void drainPendingMessages() {
		if(pendingMessages.isEmpty()) {
			return;
		}

		ChatComponent chat = mc().gui.hud.getChat();
		int pendingCount = pendingMessages.size();
		int drained = 0;

		while(!pendingMessages.isEmpty()) {
			PendingMessage pending = pendingMessages.dequeue();
			try {
				ChatUtil.messageData = pending.messageData();
				chat.addMessage(
					pending.component(),
					pending.signature(),
					/*? if <=1.20.4 {*//*pending.addedTime(),*//*?}*/
					/*? if >=26.1 {*/pending.source(),/*?}*/
					pending.tag()
					/*? if <=1.20.4 {*//*, pending.refreshing()*//*?}*/
				);
				drained++;
			} catch(RuntimeException | AssertionError e) {
				LOGGER.error("Failed to replay a queued chat message:", e);
			} finally {
				ChatUtil.messageData = ChatUtil.NIL_MESSAGE_DATA;
			}
		}

		LOGGER.info("Replayed {} of {} pending chat messages", drained, pendingCount);
	}

	/**
	 * Hides the most recent messages in chat, so they don't render instantly when
	 * restored or when a boundary line is added. This is done by setting {@link
	 * GuiMessage.Line#addedTime} to a calculated value. Avoids iterating through
	 * the entire list by exiting from the loop after hitting the first message
	 * that is already old enough to not render.
	 */
	public static void hideRecentMessages() {
		if(messageCount() > 0 && historyCount() > 0) {
			int ticks = mc().gui./*? if >26.1.2 {*/hud./*?}*/getGuiTicks();
			var visibles = mc().gui.hud.getChat().trimmedMessages;

			// sets all messages (restored and boundary line) to an addedTime of -200 to prevent instant rendering! (#42)
			// now adds the message's addedTime to account for any extra offsets from the deserialization desync from the main game thread
			for(int i = 0; i < visibles.size(); i++) {
				var l = visibles.get(i);
				if(ticks - l.addedTime() < 200) {
					int newTime = -(200 + l.addedTime());
					/*? if >=26.1 {*/var lp = l.parent();/*?}*/
					visibles.set(i, new GuiMessage.Line(
						/*? if >=26.1 {*/new GuiMessage(newTime, lp.content(), lp.signature(), lp.source(), lp.tag())/*?} else {*//*newTime*//*?}*/,
						l.content(),
						/*? if <=1.21.11 {*//*l.tag(),*//*?}*/
						l.endOfEntry()
					));
				} else {
					break; // only the most recent messages need to be checked, the rest are guaranteed to be old enough
					// note: this assumes the list is continuous, which should always be true, but who knows
				}
			}
		}
	}

    /**
     * Attempts to load the chat log from {@link #PATH} and restore it into the game.
	 * Only does so if the chat log is {@linkplain Config#chatlog enabled in the config}
	 * and hasn't been deserialized yet (when {@link #messages} and {@link #history}
	 * are both still equal to {@link #EMPTY_LIST}). <b>Executed on an {@linkplain
     * Util#ioPool() I/O worker thread} to avoid freezing the render
	 * thread.</b>
	 *
	 * @param force {@code true} to force loading the chat log even if it's been
	 * loaded in the current session, {@code false} otherwise.
	 *
	 * @implNote Since 1.21.9, {@link #restore()} must be executed on the main render
	 * thread, presumably due to accessing the chat HUD. This is currently achieved through
	 * {@link Minecraft}'s implementation of {@link java.util.concurrent.Executor}, which
	 * assumes the render thread will always be used.
     */
	public static void load(boolean force) {
		if(config.chatlog && ((messages == EMPTY_LIST && history == EMPTY_LIST) || force)) {
			if(isWorking()) {
				return;
			}

			restoreState = RestoreState.LOADING;
			try {
				CompletableFuture.runAsync(ChatLog::deserialize, Util.ioPool())
					.whenCompleteAsync((unused, error) -> finishLoading(error), mc());
			} catch(RuntimeException e) {
				finishLoading(e);
			}
        }
    }

    /**
     * Ticks {@link #ticksUntilSave} down by 1.
     *
     * @implNote
     * <ol>
     *     <li>Saves the chat log if {@link Config#chatlogSaveInterval}
     *     is greater than 0 AND if {@link #ticksUntilSave} is 0.</li>
     *     <li>Decrements {@link #ticksUntilSave} by 1.</li>
     *     <li>If {@link #ticksUntilSave} is less than 0, resets to
     *     {@link Config#chatlogSaveInterval} *
     *     {@value SharedConstants#TICKS_PER_MINUTE}</li>
     * </ol>
     */
    public static void tickSaveCounter() {
        if(config.chatlogSaveInterval > 0 && ticksUntilSave == 0) {
			serialize();
		}

        ticksUntilSave--;

        if(ticksUntilSave < 0) {
			ticksUntilSave = config.chatlogSaveInterval * SharedConstants.TICKS_PER_MINUTE;
		}
    }

    /**
     * Saves the chat log if the save interval is
     * disabled and the game is paused.
     */
	public static void saveIfPaused(Screen screen) {
        if(config.chatlogSaveInterval == 0 && (screen instanceof PauseScreen || !mc().isWindowActive())) {
			serialize();
		}
    }
}