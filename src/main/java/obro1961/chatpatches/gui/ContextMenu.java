package obro1961.chatpatches.gui;

import com.google.common.collect.Iterables;
import com.google.gson.JsonParseException;
import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.InputConstants;
import it.unimi.dsi.fastutil.ints.Int2ObjectFunction;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.*;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.Mth;
import net.minecraft.util.StringUtil;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import obro1961.chatpatches.accessor.ChatComponentAccess;
import obro1961.chatpatches.accessor.ChatScreenAccess;
import obro1961.chatpatches.mixin.gui.ChatScreenMixin;
import obro1961.chatpatches.util.RenderUtil;
import obro1961.chatpatches.util.TextUtil;
import obro1961.chatpatches.util.VersionUtil;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import oshi.util.Memoizer;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static net.minecraft.network.chat.CommonComponents.EMPTY;
import static net.minecraft.network.chat.Component.literal;
import static obro1961.chatpatches.ChatPatches.*;
import static obro1961.chatpatches.util.ChatUtil.*;

//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
//?}
//? if <1.20.2 {
/*import net.minecraft.resources.ResourceLocation;
*///?}
//? if >=1.21.9 {
import net.minecraft.world.entity.player.PlayerSkin;
//?} elif >=1.20.2 {
/*import net.minecraft.client.resources.PlayerSkin;
*//*?}*/

/**
 * Represents the context menu that appears when a chat message is right-clicked.
 * Controls the behavior and raw rendering of the menu buttons, as well as the
 * logic for utilizing, processing, and copying data from the selected message.
 */
public class ContextMenu implements GuiEventListener {
	public static final String LANG_PREFIX = "text.chatpatches.context.";
	/** The rows that other mods can add their buttons to or below, see {@link #addTo(String)} and {@link #addBelow(String)}. */
	public static final String ROW_COPY = "copy", ROW_REPLY = "reply", ROW_DELETE = "delete";

	private static final int BUTTON_HEIGHT = 14;
	private static final int BUTTON_PADDING = 4;
	/** The height of the line between two sections of buttons. */
	private static final int DIVIDER_HEIGHT = 3;
	/**
	 * Slightly modified from <a href="https://stackoverflow.com/a/163398">StackOverflow</a>
	 * to not include file links. Memoized to avoid recompiling the regex every time, and so
	 * it's only compiled when needed.
	 */
	private static final Supplier<Pattern> URL_PATTERN = Memoizer.memoize(() -> Pattern.compile("(?:https?://|www)[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]"));

	private static Minecraft mc() { return Minecraft.getInstance(); }
	private static MutableComponent translate(String key, Object... args) { return Component.translatable(LANG_PREFIX + key, args); }

	// region [IDs]
	static final Function<Object, Component> UNKNOWN = (id) -> translate("unknown", TextUtil.asText(id)).withStyle(ChatFormatting.RED);
	static final Component MENU_STRING = translate("copyText");
	static final Component RAW_TEXT = translate("rawText");
	static final Component FORMATTED_STR = translate("formattedString");
	static final Component NO_TIMESTAMP_TEXT = translate("noTimestampText");
	static final Component NO_DUPE_TEXT = translate("noCounterText");
	static final Component JSON_STR = translate("jsonString");
	static final Component TIMESTAMP = translate("timestampText");
	static final Component TIMESTAMP_HOVER = translate("timestampHoverText");
	static final Component FORMATTED_TIME = translate("formattedTime");
	static final Component UNIX = translate("unix");
	static final Component COUNTER_TEXT = translate("counterText");
	static final Component COUNTER_VALUE = translate("counterValue");
	static final Int2ObjectFunction<Component> LINK_N = (n) -> translate("linkN", n);
	static final Component NAME = translate("name");
	static final Component UUID = translate("uuid");
	static final Component MENU_REPLY = translate("reply");
	static final Component MENU_DELETE = translate("delete");
	// endregion

	/**
	 * Associates every widget with its relevant
	 * identifiers, which condenses accessing and
	 * mutating operations while also keeping
	 * ugly utility methods constrained in-scope
	 * and out of sight. Sorts the buttons into
	 * rows with a submenu each, and places them.
	 */
	private final Grid grid;

	// reference variables kept primarily for rendering and elegance
	/**
	 * The ChatScreen this menu is contained within.
	 * If {@link #noOp} is {@code false}, this field
	 * is guaranteed to be non-null. However, if
	 * {@link #noOp} is {@code true}, this field may
	 * or may not be null.
	 */
	@Nullable
	private final ChatScreen screen;
	private final ChatComponent chat;

	// variables derived from selected message
	public final RenderUtil.MousePos clickPos;
	private final GuiMessage selectedLine;
	private final GameProfile messageSender;
	/**
	 * The index of the visible message in {@link ChatComponent#trimmedMessages}
	 * that is also {@linkplain GuiMessage.Line#endOfEntry EoE}. Used
	 * for simplifying and optimizing {@link #extractSelectionOutline(GuiGraphicsExtractor)}
	 * and for calculating {@link #visibleLines}.
	 */
	private final int visibleMessageIndex;
	/**
	 * The number of visible lines in the selected message. Used for
	 * simplifying and optimizing {@link #extractSelectionOutline(GuiGraphicsExtractor)}.
	 */
	private final int visibleLines;

	/**
	 * If true, effectively disables this context menu, meaning
	 * it will do nothing when interacted with. This is used when
	 * a passed parameter is invalid, the context menu is not
	 * needed yet, it's disabled in the config, or for closing
	 * the menu.
	 */
	private boolean noOp = false;

	// submenu hover state
	/** The {@link Grid.Entry#groupId} of the submenu being shown, or {@code -1} if none is. */
	private int openGroup = -1;
	/** The current cursor position. */
	private double mouseX, mouseY;
	/** The last cursor position that was inside the open group, or closing in on its submenu. */
	private double anchorX, anchorY;
	private long anchorTime;
	/** Whether another main button is hovered, but only because it's on the way to the open submenu. */
	private boolean submenuSwitchPending = false;

	/**
	 * Creates a new context menu at the specified mouse position.
	 * Returns a {@linkplain #noOp non-operational} menu if either
	 * coordinate is negative, the selected message is invalid, or
	 * if the context menu is disabled in the config.
	 *
	 * <p>Not to be confused with {@link #init(Consumer)}, which
	 * populates, configures, and positions the button widgets.
	 *
	 * @see ChatScreenMixin#contextMenu
	 * @see ChatScreenMixin#mouseClickedEvents(MouseButtonEvent, boolean, CallbackInfoReturnable)
	 */
	public ContextMenu(ChatScreen screen, double mX, double mY) {
		if(!config.contextMenu || mX < 0 || mY < 0)
			noOp = true;

		// critical fields
		this.clickPos = RenderUtil.MousePos.of(mX, mY);
		this.grid = new Grid();

		// reference and optimization fields
		this.chat = mc().gui.hud.getChat();
		var access = (ChatComponentAccess) chat;
		this.screen = noOp ? null : screen;

		// selected fields
		/*? if >=26.1 {*/
		// the clicked line knows exactly which message it's from. going through indices isn't reliable, because
		// messages received during a search are visible but not in the search results, which offsets everything
		int clickedIndex = noOp ? -1 : access.getEoEIndex(mX, mY);
		if(clickedIndex == -1) {
			noOp = true;
		}

		this.selectedLine = noOp ? NIL_HUD_LINE : chat.trimmedMessages.get(clickedIndex).parent();
		this.visibleMessageIndex = clickedIndex;
		/*?} else {*/
		/*// ensures the search results are copied properly, when present
		var searchResults = noOp ? ObjectList.<GuiMessage>of() : ((ChatScreenAccess) screen).getSearchResults();
		var messages = searchResults.isEmpty() ? chat.allMessages : searchResults;
		int messageIndex = noOp ? -1 : access.getGuiMessageIndex(mX, mY);

		if(messageIndex == -1) {
			noOp = true;
		}

		this.selectedLine = noOp ? NIL_HUD_LINE : Iterables.get(messages, messageIndex, NIL_HUD_LINE);
		this.visibleMessageIndex = noOp ? -1 : message2Visible(messageIndex);
		*//*?}*/
		this.visibleLines = noOp ? 0 : Util.make(() -> {
			var visibles = chat.trimmedMessages;

			// if the line before (+) this visible message isn't EoE, we need to account for it(them?)
			int l = 1; // minimum of one line
			for(int j = visibleMessageIndex + 1; j < visibles.size() && !visibles.get(j).endOfEntry(); j++) {
				l++;
			}

			return l;
		});

		this.messageSender = extractMessageSender(selectedLine.content());
	}


	/**
	 * Registers a button in the {@linkplain #grid button grid}. This is done by
	 * creating a new {@link Button} (or similarly-implemented one if
	 * {@code icon} is specified) according to the passed id, copy text
	 * supplier, press action, and coordinates (the local row and
	 * absolute column).
	 *
	 * @param col The column in the grid menu where the button should be
	 * placed. Main buttons are always in column 0, and hover
	 * buttons are in columns ≥1.
	 * @param icon An {@link Item} or {@link PlayerSkin} object to
	 * render over the leftmost button area, or {@code null}
	 * to not render anything extra.
	 */
	private void registerButton(Component id, int col, Object icon, Supplier<Component> tooltipCopyTextSupplier, Button.OnPress pressAction) {
		int w = mc().font.width(id) + 2 * BUTTON_PADDING;
		int h = BUTTON_HEIGHT + BUTTON_PADDING;

		Button b = Button.builder(id, me -> {
			if(noOp) {
				return;
			}

			Component copyText = tooltipCopyTextSupplier != null ? tooltipCopyTextSupplier.get() : EMPTY;
			String copyStr = stripHeads(StringUtil.stripColor(copyText.getString()));
			if(!copyStr.isEmpty()) {
				mc().keyboardHandler.setClipboard(copyStr);
				pushInfoToast(translate("copied").withStyle(ChatFormatting.GREEN), copyText);
			}

			if(pressAction != null) {
				pressAction.onPress(me);
			}
		}).bounds(clickPos.xInt(), clickPos.yInt(), w, h).build();

		if(icon != null) {
			// idea: make the button *not* adjust the text if it doesnt need to
			// accounts for the 16x16 icon on the left with the +16 and prefixed 4 spaces (each of width 4) in the id label
			b = new Button/*? if >=1.21.11 >> '('*/.Plain(b.getX(), b.getY(), b.getWidth() + 16, b.getHeight(), literal("    ").append(id), b.onPress, Button.DEFAULT_NARRATION) {
				/*
				 * Render replacements shouldn't be kept when applied to the versioned
				 * out comments; unfortunately, this is atrocious to do automatically.
				 */
				@Override
				protected void /*? if >=1.21.11 {*/extractContents(/*?} else {*//*extractWidget(*//*?}*/ GuiGraphicsExtractor graphics, int mX, int mY, float delta) {
					/*? if >=1.21.11 { *space padding below blocks ~condense_extract_args~* */
					// both lines pulled from Button.Plain
					extractDefaultSprite( graphics );
					extractDefaultLabel(graphics.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));
					/*?} else {*/
					/*super.extractWidget(graphics, mX, mY, delta);
					*//*?}*/

					if(icon instanceof Item item) {
						graphics./*? if >=26.1 {*/fakeItem/*?} else {*//*renderFakeItem*//*?}*/(item.getDefaultInstance(), this.getX() + 1, this.getY() + 1);
					} else if(icon instanceof /*? if >=1.20.2 {*/PlayerSkin/*?} else {*//*ResourceLocation*//*?}*/ playerSkin) {
						/*? if >=26.1 {*/PlayerFaceExtractor.extractRenderState/*?} else {*//*PlayerFaceRenderer.draw*//*?}*/(graphics, playerSkin, this.getX() + 1, this.getY() + 1, 16);
					}
				}

				@Override
				public String toString() {
					// hopefully helps with debugging
					return "ContextMenu.IconButton[id=" + id.getString() + ", icon=" + icon + "]";
				}
			};
		}

		// set here so buttons with an icon don't have theirs deleted
		if(tooltipCopyTextSupplier != null) {
			b.setTooltip(Tooltip.create( tooltipCopyTextSupplier.get() )); //Text.of( tooltipCopyTextSupplier.get().getString().replace(Formatting.FORMATTING_CODE_PREFIX, '&') )
		}

		grid.add(id, b, col, tooltipCopyTextSupplier, pressAction);
	}

	/**
	 * Registers a <b>main</b> button that gets its copy text
	 * from {@code proxyId} and does <b>not</b> perform an
	 * extra press action. If provided, it draws the given object
	 * over the leftmost button area.
	 *
	 * @see #MENU_STRING
	 */
	private void registerProxyButton(Component id, Component proxyId, Object icon) {
		if(id.equals(proxyId)) {
			logReportMsg(new IllegalArgumentException("Cannot register proxy action button with own id '" + id.getString() + "'"));
			return;
		}

		// copies the proxy button's text by executing its press action instead
		//noinspection DataFlowIssue: parameter is never used anyway
		registerButton(id, 0, icon, null, me -> {
			Grid.Entry main = grid.entryOf(me);
			Grid.Entry proxy = main == null ? null : grid.findInGroup(main.groupId(), proxyId);
			if(proxy != null) {
				proxy.button().onPress(/*? if >=1.21.9 {*/null/*?}*/);
			}
		});
		grid.current.proxy = proxyId;
	}

	/**
	 * Registers a <b>main</b> button that <b>does</b> perform
	 * an extra press action. If provided, it draws the given
	 * icon over the leftmost button area.
	 *
	 * @see #MENU_REPLY
	 * @see #MENU_DELETE
	 */
	private void registerActionButton(Component id, Object icon, Button.OnPress pressAction) {
		registerButton(id, 0, icon, null, pressAction);
	}

	/**
	 * Registers a button that gets its copy text from
	 * a <b>supplier</b> and does <b>not</b> perform an
	 * extra press action. If provided, it draws the given
	 * icon over the leftmost button area.
	 *
	 * @see #registerCopyButton(Component, Object, Component)
	 * @see #TIMESTAMP
	 * @see #TIMESTAMP_HOVER
	 * @see #FORMATTED_TIME
	 * @see #UNIX
	 */
	private void registerCopyButton(Component id, int col, Object icon, Supplier<Component> tooltipCopyTextSupplier) {
		registerButton(id, col, icon, tooltipCopyTextSupplier, null);
	}

	/**
	 * Registers a <b>hover</b> button with <b>precalculated</b>
	 * copy text that does <b>not</b> perform an extra press action.
	 *
	 * @see #registerCopyButton(Component, int, Object, Supplier)
	 */
	private void registerCopyButton(Component id, Object icon, Component tooltipCopyText) {
		registerButton(id, 1, icon, () -> tooltipCopyText, null);
	}

	/**
	 * For other mods: the hover buttons registered next go to the top of the given row's
	 * submenu, as a section of their own.
	 *
	 * @param row {@link #ROW_COPY}, {@link #ROW_REPLY} or {@link #ROW_DELETE}
	 * @return {@code false} if this message has no such row, in which case nothing changes.
	 */
	public boolean addTo(String row) {
		return grid.addTo(row);
	}

	/**
	 * For other mods: the main buttons registered next go right below the given row
	 * instead of to the end of the menu, with a line between them and the rows after it.
	 *
	 * @param row {@link #ROW_COPY}, {@link #ROW_REPLY} or {@link #ROW_DELETE}
	 * @return {@code false} if this message has no such row, in which case nothing changes.
	 */
	public boolean addBelow(String row) {
		return grid.addBelow(row);
	}

	/** Starts a new section: a line is drawn above the button registered next. */
	public void divider() {
		grid.dividerNext = true;
	}


	/**
	 * Initializes the context menu by registering all buttons,
	 * their features, and by positioning everything correctly.
	 * Takes the {@link Screen#addWidget(GuiEventListener)}
	 * method and registers all buttons with it. Does nothing
	 * if the menu is {@linkplain #noOp disabled}.
	 *
	 * @implNote Registers three rows. Everything that can be copied is in the
	 * first one, in sections that are only there if the message has them:
	 * <ol>
	 *     <li>{@link #MENU_STRING}: {@link #RAW_TEXT}, {@link #FORMATTED_STR},
	 *     {@link #NO_TIMESTAMP_TEXT}, {@link #NO_DUPE_TEXT}, {@link #JSON_STR};
	 *     {@link #TIMESTAMP}, {@link #TIMESTAMP_HOVER}, {@link #FORMATTED_TIME}, {@link #UNIX};
	 *     {@link #COUNTER_TEXT}, {@link #COUNTER_VALUE}; {@link #LINK_N} (for each link);
	 *     {@link #NAME}, {@link #UUID}</li>
	 *     <li>If the message sender is a player: {@link #MENU_REPLY}</li>
	 *     <li>{@link #MENU_DELETE}</li>
	 * </ol>
	 * Finally, updates and syncs the button positions and registers them
	 * with the {@link Screen#addWidget(GuiEventListener)} method.
	 *
	 * @see ChatScreenMixin#initSearchWidgets(CallbackInfo)
	 */
	public void init(Consumer<AbstractButton> addSelectableChild) {
		if(noOp) return;

		Component text = selectedLine.content();
		Component timestamp = getPart(text, TIMESTAMP_INDEX);
		boolean timestamped = !timestamp.getString().isBlank();
		Component counter = getPart(text, DUPE_INDEX);
		boolean duped = text.getSiblings().size() > DUPE_INDEX && !counter.getString().isEmpty();


		// everything that can be copied is in one row, with a section for each kind
		registerProxyButton(MENU_STRING, RAW_TEXT, Items.OAK_SIGN);
		grid.current.name = ROW_COPY;
			registerCopyButton(RAW_TEXT, Items.PAPER, text);
			registerCopyButton(FORMATTED_STR, Items.GLOW_INK_SAC, literal(TextUtil.toLegacyString(text, true)));
			if(timestamped) {
				registerCopyButton(NO_TIMESTAMP_TEXT, Items.PAPER, TextUtil.newSiblings(text, text.getSiblings().subList(MESSAGE_INDEX, text.getSiblings().size())));
			}
			if(duped) {
				registerCopyButton(NO_DUPE_TEXT, Items.PAPER, TextUtil.newSiblings(text, text.getSiblings().subList(TIMESTAMP_INDEX, DUPE_INDEX)));
			}
			registerCopyButton(JSON_STR, Items.WRITABLE_BOOK,
				TextUtil.UNSAFE_CODEC.encodeStart(VersionUtil.addSerializationContext(NbtOps.INSTANCE), text)
					.resultOrPartial(e -> logReportMsg(new JsonParseException(e)))
					.map(NbtUtils::toPrettyComponent)
					.orElse(UNKNOWN.apply(JSON_STR))
			);
			// todo: OG_JSON_STR - json of the original message w/o CPS mods - some sort of check should determine if we can just use the time/dupe-stripped text or if reconstruction is needed

			// time buttons - conditional (if a timestamp exists)
			if(timestamped) {
				divider();
				registerCopyButton(TIMESTAMP, Items.CLOCK, timestamp);

				// registers TIMESTAMP_HOVER if the timestamp has hover text in its style
				HoverEvent event = timestamp.getStyle().getHoverEvent();
				Optional<Component> optional =
					//? if >=1.21.5 {
					event instanceof HoverEvent.ShowText(Component value)
						? Optional.of(value)
					//?} else {
					/*event != null
						? Optional.of(event.getValue(HoverEvent.Action.SHOW_TEXT))
					*//*?}*/
						: Optional.empty();
				optional.ifPresent(hoverText -> registerCopyButton(TIMESTAMP_HOVER, Items.CLOCK, hoverText));

				String unix = timestamp.getStyle().getInsertion();
				registerCopyButton(FORMATTED_TIME, 1, Items.CLOCK, () -> {
					if(unix != null && !unix.isEmpty() && config.contextTimeFormat != null && !config.contextTimeFormat.isBlank()) {
						try {
							long millis = Long.parseLong(unix);
							return literal(new SimpleDateFormat(config.contextTimeFormat).format(new Date(millis)));
						} catch(Exception e) {
							logReportMsg(e);
						}
					}
					return UNKNOWN.apply(FORMATTED_TIME);
				});
				registerCopyButton(UNIX, 1, Items.CLOCK, () ->
					unix != null && !unix.isEmpty() ? literal(unix) : UNKNOWN.apply(UNIX)
				);
			}

			// dupe counter buttons - conditional
			if(duped) {
				divider();
				registerCopyButton(COUNTER_TEXT, Items.REPEATER, counter);
				registerCopyButton(COUNTER_VALUE, Items.REPEATER, literal(counter.getString().replaceAll("(§\\d)|\\D", "").trim()));
			}

		// link buttons - conditional
		ObjectList<String> webLinks = Util.make(new ObjectArrayList<>(), l -> {
			Matcher matcher = URL_PATTERN.get().matcher(text.getString());
			while(matcher.find()) {
				l.add(matcher.group());
			}
		});
		ObjectList<String> filePaths = Util.make(new ObjectArrayList<>(), l ->
			text.visit((style, str) -> {
				//? if >=1.21.5 {
				if(style.getClickEvent() instanceof ClickEvent ce && (ce instanceof ClickEvent.OpenUrl || ce instanceof ClickEvent.OpenFile)) {
					boolean isUrl = ce instanceof ClickEvent.OpenUrl;
					String link = isUrl ? ((ClickEvent.OpenUrl)ce).uri().toString() : ((ClickEvent.OpenFile)ce).path();
					if(link != null && !link.isBlank()) {
						if(isUrl && !webLinks.contains(link)) {
							webLinks.add(link);
						} else if(!isUrl && !l.contains(link)) {
							l.add(link);
						}
					}
				}
				//?} else {
				/*if((Object)style.getClickEvent() instanceof ClickEvent ce && (Object)ce.getValue() instanceof String v && !v.isBlank()) {
					if(ce.getAction() == ClickEvent.Action.OPEN_URL && !webLinks.contains(v)) {
						webLinks.add(v);
					} else if(ce.getAction() == ClickEvent.Action.OPEN_FILE && !l.contains(v)) {
						l.add(v);
					}
				}
				*///?}
				return Optional.empty();
			}, Style.EMPTY));
		if(!webLinks.isEmpty() || !filePaths.isEmpty()) {
			Item chain = Items./*? if >=1.21.9 {*/IRON_CHAIN/*?} else {*//*CHAIN*//*?}*/;
			divider();

			int l = 0; // link index
			for(; l < filePaths.size(); l++) {
				registerCopyButton(LINK_N.apply(l + 1), chain, literal(ChatFormatting.GOLD + "" + ChatFormatting.UNDERLINE + filePaths.get(l)));
			}

			int filePathOffset = l; // ensures we're not trying to access out-of-bounds indices bc these are separate lists
			for(; l - filePathOffset < webLinks.size(); l++) {
				registerCopyButton(LINK_N.apply(l + 1), chain, literal(ChatFormatting.BLUE + "" + ChatFormatting.UNDERLINE + webLinks.get(l - filePathOffset)));
			}
		}

		// sender buttons - conditional
		if( !NIL_SENDER.equals(messageSender) ) {
			var name = messageSender./*? if >=1.21.9 {*/name/*?} else {*//*getName*//*?}*/();
			var id = messageSender./*? if >=1.21.9 {*/id/*?} else {*//*getId*//*?}*/();

			divider();
			registerCopyButton(NAME, Items.NAME_TAG, literal(name));
			registerCopyButton(UUID, Items.NAME_TAG, literal(id.toString()));

			registerActionButton(
				MENU_REPLY,
				(Object)mc().getConnection().getPlayerInfo(id) instanceof PlayerInfo info ? info./*? if >=1.20.2 {*/getSkin/*?} else {*//*getSkinLocation*//*?}*/() : Items.PLAYER_HEAD, // prefer real skin
				me -> screen.input.setValue(TextUtil.fillVars(config.contextReplyFormat, name))
			);
			grid.current.name = ROW_REPLY;
		}

		registerActionButton(MENU_DELETE, Items.BARRIER, me -> {
			if(config.contextDeletionWarning) {
				mc().gui.setScreen(new DeletionWarningScreen(screen, selectedLine));
			} else {
				deleteMessage(selectedLine, config.contextDeletionSizzle);
			}
		});
		grid.current.name = ROW_DELETE;

		grid.updateButtonMetadata();
		grid.buttons().forEach(addSelectableChild);
	}

	/**
	 * Renders the context menu at the position specified by
	 * {@link #clickPos} and highlights its selected message
	 * in chat.
	 *
	 * @see #extractSelectionOutline(GuiGraphicsExtractor)
	 * @see #extractMenuButtons(GuiGraphicsExtractor)
	 *
	 * @see ChatScreenMixin#extractCustomWidgets(GuiGraphicsExtractor, CallbackInfo)
	 */
	public void extractRenderState(GuiGraphicsExtractor graphics, int mX, int mY, float delta) {
		if(noOp) {
			return;
		}

		extractSelectionOutline(graphics, mX, mY, delta);
		extractMenuButtons(graphics, mX, mY, delta);
	}

	/**
	 * Renders a selection outline around the hovered message lines
	 * in the chat, to indicate which message will be copied.
	 */
	@SuppressWarnings("unused") // conforms parameters to the Minecraft render signature style
	private void extractSelectionOutline(GuiGraphicsExtractor graphics, int mX, int mY, float delta) {
		int visibleIndex = currentVisibleIndex();
		if(visibleLines == 0 || visibleIndex == -1) {
			return;
		}

		int hoveredParts = visibleLines;
		double s = chat.getScale();
		int lH = chat.getLineHeight();
		int sW = Mth.ceil(chat.getWidth() / s); // scaled width
		int sH = Mth.floor((mc().getWindow().getGuiScaledHeight() - ChatComponent.BOTTOM_MARGIN) / s); // scaled height
		int shift = Mth.floor(config.calcDynamicChatShift() / s);
		int i = visibleIndex - chat.chatScrollbarPos;
		int hoveredY = sH - (i * lH) - shift;

		graphics.pose().pushMatrix();
		graphics.pose().scale((float) s, (float) s /*? if <=1.21.5 {*//*, 1.0f*//*?}*/);

		int borderW = sW + 8;
		int scissorY1 = Mth.floor((sH - (chat.getLinesPerPage() * lH) - shift - 1) * s);
		int scissorY2 = Mth.floor((sH - shift + 1) * s);
		int selectionY1 = hoveredY - (lH * hoveredParts);
		int selectionH = (lH * hoveredParts) + 1;

		// cuts off any of the selection rect that goes past the chat hud
		graphics.enableScissor(0, scissorY1, borderW, scissorY2);
		graphics./*? if >=26.1 {*/outline/*?} else {*//*renderOutline*//*?}*/(0, selectionY1, borderW, selectionH, RenderUtil.opaque(config.contextOutlineColor));
		graphics.disableScissor();

		graphics.pose().popMatrix();
	}

	private void extractMenuButtons(GuiGraphicsExtractor graphics, int mX, int mY, float delta) {
		if(submenuSwitchPending) {
			updateHover(); // the cursor may have stopped on the way to the submenu
		}
		// submenus last, so they're never covered by main buttons
		grid.all().filter(Grid.Entry::isMain).forEach(e -> e.button().extractRenderState(graphics, mX, mY, delta));
		extractDividers(graphics, false);
		grid.all().filter(Grid.Entry::isHover).forEach(e -> e.button().extractRenderState(graphics, mX, mY, delta));
		extractDividers(graphics, true);
	}


	/**
	 * If the tab key is pressed and the menu isn't disabled,
	 * checks if the chat screen is hovered/focused on a menu
	 * button, and if so {@linkplain #updateButtons(Optional)
	 * updates the buttons} accordingly. Otherwise, tries to
	 * press the selected button if it's part of the menu.
	 *
	 * @return {@code true} if the menu was successfully updated
	 * or if a button was pressed, otherwise {@code false} if the
	 * menu is {@linkplain #noOp disabled}.
	 *
	 * @see ChatScreenMixin#allowContextMenuKeyPressing(KeyEvent, CallbackInfoReturnable)
	 */
	@Override
	public boolean keyPressed(KeyEvent key) {
		if(noOp) {
			return false;
		}

		GuiEventListener focused = screen.getFocused();
		if(/*? if >=1.21.9 {*/ key.key() /*?} else {*//*keyCode*//*?}*/ == InputConstants.KEY_TAB) {
			if(focused instanceof AbstractButton tabbed && grid.contains(tabbed)) {
				updateButtons(Optional.of(tabbed));
				return true; // true - extra KeyCodes.isToggle check does NOT pass
			}
		}

		// true - extra KeyCodes.isToggle check DOES pass
		return grid.contains(focused) && focused.keyPressed(/*$ key_args {*/key/*$}*/);
	}

	/**
	 * Handles the logic for triggering button click events,
	 * aka copying text, whenever the mouse is clicked.
	 *
	 * @return {@code true} if any of the menu buttons were
	 * 			clicked, {@code false} otherwise.
	 *
	 * @see ChatScreenMixin#mouseClicked(MouseButtonEvent, boolean)
	 */
	@Override
	public boolean mouseClicked(MouseButtonEvent mouse, boolean bl) {
		//? if >=1.21.9 {
		double mX = mouse.x(), mY = mouse.y();
		int button = mouse.button();
		//?}

		if(!noOp && button == InputConstants.MOUSE_BUTTON_LEFT) {
			Optional<AbstractButton> opt = getHoveredButton(mX, mY);
			// whether the button at (mX, mY) was clicked or not, otherwise return false and close the menu
			return opt.isPresent() && opt.get().mouseClicked(/*$ mouse_args {*/mouse, bl/*$}*/);
		}

		return false; // signifies that the menu should be closed (clicked off)
	}

	/**
	 * Handles the logic for showing and hiding buttons when
	 * the mouse is moved over the context menu: Stores the
	 * result of calling {@link #getHoveredButton(double, double)}
	 * and checks if it's different from the currently focused
	 * element, and if so, passes the result to {@link
	 * #updateButtons(Optional)}. This optimizes the somewhat
	 * expensive, iterative {@link #updateButtons(Optional)} call
	 * by only calling it when a new button is hovered over.
	 *
	 * @see ChatScreenMixin#mouseMoved(double, double)
	 */
	@Override
	public void mouseMoved(double mX, double mY) {
		mouseX = mX;
		mouseY = mY;
		updateHover();
	}

	private void updateHover() {
		submenuSwitchPending = false;
		if(noOp) {
			return;
		}

		Optional<AbstractButton> opt = getHoveredButton(mouseX, mouseY);
		Grid.Entry hovered = grid.entryOf(opt.orElse(null));

		if(hovered != null && openGroup != -1 && hovered.groupId() != openGroup && isHeadingToSubmenu()) {
			submenuSwitchPending = true; // just passing by, keep the current submenu open
			return;
		}
		if(hovered != null) {
			moveAnchor();
		}

		if(opt.orElse(null) != screen.getFocused())
			updateButtons(opt); // only update (and subsequently iterate through) every button if a new one is hovered over!
	}

	private void moveAnchor() {
		anchorX = mouseX;
		anchorY = mouseY;
		anchorTime = Util.getMillis();
	}

	/** @see MenuGeometry#isHeadingTo */
	private boolean isHeadingToSubmenu() {
		MenuGeometry.Submenu submenu = grid.submenus.get(openGroup);
		if(submenu == null) {
			return false;
		}
		if(MenuGeometry.isHeadingTo(submenu.area(), anchorX, anchorY, mouseX, mouseY)) {
			moveAnchor(); // got closer, so allow some more time
			return true;
		}
		// not moving (closer), so only wait a moment
		return mouseX == anchorX && mouseY == anchorY && Util.getMillis() - anchorTime < MenuGeometry.TRAVEL_GRACE_MS;
	}

	/** Draws the lines between sections, of either the main column or the open submenu. */
	private void extractDividers(GuiGraphicsExtractor graphics, boolean ofSubmenu) {
		for(Grid.Divider divider : grid.dividers) {
			if(ofSubmenu ? divider.groupId() != openGroup : divider.groupId() != Grid.MAIN_COLUMN) {
				continue;
			}
			MenuGeometry.Rect area = divider.area();
			graphics.fill(area.x(), area.y(), area.x() + area.w(), area.y() + area.h(), 0xFF000000);
			graphics.fill(area.x() + 2, area.y() + 1, area.x() + area.w() - 2, area.y() + area.h() - 1, 0xFFA0A0A0);
		}
	}

	public boolean isMouseOver(double mX, double mY) {
		return getHoveredButton(mX, mY).isPresent();
	}

	/**
	 * @return The current index of the selected message's {@linkplain GuiMessage.Line#endOfEntry
	 * EoE} visible line, which changes when messages are received or removed while the menu is
	 * open. {@code -1} if it's no longer visible.
	 */
	private int currentVisibleIndex() {
		/*? if >=26.1 {*/
		var visibles = chat.trimmedMessages;
		for(int j = 0; j < visibles.size(); j++) {
			if(visibles.get(j).endOfEntry() && visibles.get(j).parent() == selectedLine) {
				return j;
			}
		}
		return -1;
		/*?} else {*/
		/*return visibleMessageIndex;*/
		/*?}*/
	}

	/**
	 * Marks the context menu {@linkplain #noOp disabled},
	 * unhooks all button widgets provided by this context
	 * menu (created in {@link #init(Consumer)}) from the
	 * screen, then clears all stored fields and focuses
	 * the {@link ChatScreen#input}. It must be focused
	 * at this specific time to ensure the focus call isn't
	 * ignored and delegated to a (now deleted) menu button.
	 */
	public void close(Consumer<AbstractButton> remove) {
		if(noOp) {
			return; // if the menu is already disabled, it was born broken, and therefore was never initialized
		}

		noOp = true;
		grid.buttons().forEach(remove);
		grid.clear();
		screen.setFocused(screen.input);
	}

	/**
	 * @see #noOp
	 *
	 * @apiNote Intended for external
	 * (non-{@link ContextMenu}) use.
	 */
	public boolean isFunctional() {
		return !noOp;
	}

	/**
	 * Signifies if the menu is focused to allow proper
	 * tab-navigation (aka forces the menu to update its
	 * buttons on keyboard input).
	 *
	 * @see #setFocused(boolean)
	 * @see #updateButtons(Optional)
	 *
	 * @return {@code true} if the menu is
	 * {@linkplain #noOp functional} and if the
	 * {@linkplain #MENU_STRING first button} is
	 * focused, {@code false} otherwise.
	 */
	@Override
	public boolean isFocused() {
		return !noOp && !grid.buttons().isEmpty() && grid.buttons().getFirst().isFocused();
	}

	/**
	 * Marks the {@linkplain #MENU_STRING first button} (and subsequently the
	 * context menu itself) focused according to the passed parameter. Does
	 * nothing if this menu is {@linkplain #noOp disabled}.
	 */
	@Override
	@Deprecated
	public void setFocused(boolean focused) {
		if(noOp) {
			return;
		}

		if(!grid.buttons().isEmpty()) {
			grid.buttons().getFirst().visitWidgets(MENU_STRING_BUTTON -> MENU_STRING_BUTTON.setFocused(focused));
		}
	}


	/**
	 * Updates the visibility of all buttons in the context menu,
	 * focuses the hovered button, and underlines the first hover
	 * button in each group if it exists.
	 *
	 * @see #mouseMoved(double, double)
	 * @see #keyPressed(KeyEvent)
	 *
	 * @implNote
	 * <ol>
	 *	 <li>If the passed {@link Optional} is empty, ensures nothing is focused
	 *	 on in the {@linkplain #screen chat screen} and returns</li>
	 *	 <li>Otherwise, focuses the hovered button in the chat screen</li>
	 *	 <li>Then iterates through every {@linkplain Grid#groups group} and every button in those groups:</li>
	 *	 <ol>
	 *	     <li>If the iterated button is {@linkplain Grid.Entry#isHover not a main button},
	 *	     sets its visibility based on whether the hovered button is in the iterated group or not</li>
	 *	     <li>If the iterated button is the hovered button and the iterated group has at least one hover
	 *	     button, toggles the {@link Style#underlined} attribute of the group's first hovered button
	 *	     based on whether {@linkplain Grid.Entry#isMain it should show} or hide (hover button aligned
	 *	     with its main button).</li>
	 *	 </ol>
	 * </ol>
	 */
	public void updateButtons(Optional<AbstractButton> widgetOptional) {
		if(widgetOptional.isEmpty()) {
			screen.setFocused(null); // removes the selected outline from the last hovered button
			return;
		}

		AbstractButton hoveredButton = widgetOptional.get();
		Grid.Entry hoveredEntry = grid.entryOf(hoveredButton);
		if(hoveredEntry == null) {
			return;
		}
		openGroup = hoveredEntry.groupId();

		screen.setFocused(hoveredButton); // allows much more efficient update checks, see #mouseMoved(int, int)

		for(Grid.Group group : grid.groups) {
			boolean open = group.id == openGroup;
			for(Grid.Entry itr : group.entries) {
				if(itr.isHover()) {
					// if the hovered button is in the group, show all other buttons; otherwise hide them bc they're irrelevant
					itr.button().visible = open;
				}
			}

			// main buttons need to underline their copy source, unless it's the one being pointed at
			Grid.Entry proxy = open && group.proxy != null ? grid.findInGroup(group.id, group.proxy) : null;
			if(proxy != null) {
				boolean underlined = proxy.button() != hoveredButton;
				MutableComponent message = proxy.button().getMessage().copy();
				if(message.getSiblings().isEmpty()) {
					message.withStyle(s -> s.withUnderlined(underlined));
				} else {
					// only the label, not the space that's kept free for the icon
					message.getSiblings().replaceAll(part -> part.copy().withStyle(s -> s.withUnderlined(underlined)));
				}
				proxy.button().setMessage(message);
			}
		}
	}

	/**
	 * @return The button currently being hovered over, wrapped
	 * in an {@link Optional}. If the menu is {@linkplain #noOp
	 * disabled}, not hovered over, or if the parent screen wasn't
	 * specified, then an empty {@code Optional} is returned.
	 *
	 * @implNote Doesn't use {@link ContainerEventHandler#getChildAt(double, double)},
	 * since that returns any widget that was added to the screen earlier, even if it's
	 * underneath the menu. Submenus go first because they render on top.
	 */
	private Optional<AbstractButton> getHoveredButton(double mX, double mY) {
		if(noOp) {
			return Optional.empty();
		}

		AbstractButton main = null;
		for(Grid.Entry e : grid.all().toList()) {
			AbstractButton b = e.button();
			if(b.visible && new MenuGeometry.Rect(b.getX(), b.getY(), b.getWidth(), b.getHeight()).contains(mX, mY)) {
				if(e.isHover()) {
					return Optional.of(b);
				}
				main = b;
			}
		}
		return Optional.ofNullable(main);
	}


	/**
	 * Associates every widget with its relevant
	 * identifiers, which condenses accessing and
	 * mutating operations while also keeping
	 * ugly utility methods constrained in-scope
	 * and out of sight. Sorts the buttons into
	 * rows with a submenu each, and places them.
	 */
	class Grid {
		/** The {@link Divider#groupId} of the lines between main buttons. */
		static final int MAIN_COLUMN = -2;

		/**
		 * The rows of the menu from top to bottom. Each one holds its main button,
		 * followed by the hover buttons that are only visible while it's hovered over.
		 * <p>NOTE: The only group that remains constant regardless of message
		 * contents is the first group ({@link #MENU_STRING}).
		 */
		private final ObjectList<Group> groups = new ObjectArrayList<>();
		/** The placement of each group's submenu, by {@link Entry#groupId}. Set by {@link #updateButtonMetadata()}. */
		private final Map<Integer, MenuGeometry.Submenu> submenus = new HashMap<>();
		/** The lines between sections. Set by {@link #updateButtonMetadata()}. */
		private final ObjectList<Divider> dividers = new ObjectArrayList<>();

		/** The group that hover buttons are added to: the latest one, unless {@link #addTo(String)} picked another. */
		private Group current;
		/** Where in {@link #current} the next hover button goes, or {@code -1} for its end. */
		private int insertAt = -1;
		/** The group that new main buttons go below, or {@code null} for the end of the menu. */
		@Nullable
		private Group above;
		/** Whether the next button starts a new section. */
		private boolean dividerNext;
		private int nextGroupId;

		public void add(Component id, AbstractButton button, int col, Supplier<Component> tooltipCopyTextSupplier, Button.OnPress pressAction) {
			boolean newGroup = button.visible = (col == 0);
			if(newGroup) {
				// main buttons signify a new group!
				current = new Group(nextGroupId++, dividerNext);
				insertAt = -1;
				groups.add(above == null ? groups.size() : groups.indexOf(above) + 1, current);
				if(above != null) {
					above = current; // keeps the order they're registered in
				}
			} else if(current == null) {
				return; // a hover button needs a main button
			}

			Entry entry = new Entry(id, col, current.id, button, tooltipCopyTextSupplier, pressAction, !newGroup && dividerNext);
			dividerNext = false;
			if(insertAt == -1) {
				current.entries.add(entry);
			} else {
				current.entries.add(insertAt++, entry);
			}
		}

		@Nullable
		private Group named(String name) {
			for(Group group : groups) {
				if(name != null && name.equals(group.name)) {
					return group;
				}
			}
			return null;
		}

		/** @see ContextMenu#addTo(String) */
		boolean addTo(String name) {
			Group group = named(name);
			if(group == null) {
				return false;
			}
			current = group;
			insertAt = 1;
			if(group.entries.size() > 1) {
				group.entries.set(1, group.entries.get(1).dividing()); // sets the group's own buttons apart
			}
			return true;
		}

		/** @see ContextMenu#addBelow(String) */
		boolean addBelow(String name) {
			Group group = named(name);
			if(group == null) {
				return false;
			}
			above = group;
			int next = groups.indexOf(group) + 1;
			if(next < groups.size()) {
				groups.get(next).divider = true;
			}
			return true;
		}

		/** @return Every button's entry, row by row. */
		Stream<Entry> all() {
			return groups.stream().flatMap(group -> group.entries.stream());
		}

		/**
		 * @return The {@link Entry} of the given button, otherwise {@code null} if it's
		 * not a part of this menu.
		 *
		 * @implNote Never compare button text to find an entry: different submenus can
		 * have buttons with the same text, especially when other mods add their own.
		 */
		@Nullable
		@Contract("null -> null")
		public Entry entryOf(Object button) {
			if(button == null) {
				return null;
			}
			return all().filter(e -> e.button() == button).findFirst().orElse(null);
		}

		/** @return The hover {@link Entry} registered with the given id in the given group, otherwise {@code null}. */
		@Nullable
		public Entry findInGroup(int groupId, Component id) {
			List<Entry> hovers = all().filter(e -> e.groupId() == groupId && e.isHover()).toList();
			return hovers.stream().filter(e -> e.id().equals(id)).findFirst()
				.or(() -> hovers.stream().filter(e -> e.id().getString().equals(id.getString())).findFirst())
				.orElse(null);
		}

		@Contract("null -> false")
		public boolean contains(Object o) {
			return entryOf(o) != null;
		}

		public void clear() {
			submenus.clear();
			dividers.clear();
			groups.clear();
		}

		/** @return Every button in the order it's shown in, which is the order that tabbing goes through them. */
		public List<AbstractButton> buttons() {
			return all().map(Entry::button).toList();
		}

		/**
		 * Places all buttons. Synchronizes the widths of the main buttons
		 * (col 0) together, and the hover buttons (col 1) by group, so they
		 * are all the same width. Additionally, ensures the entire menu is
		 * visible on-screen by shifting it up and/or left if necessary.
		 */
		public void updateButtonMetadata() {
			int w = mc().getWindow().getGuiScaledWidth();
			int h = mc().getWindow().getGuiScaledHeight();
			int buttonH = BUTTON_HEIGHT + BUTTON_PADDING;

			int mainWidth = 8 * BUTTON_PADDING;
			int mainHeight = 0;
			int widestSubmenu = 0;
			for(Group group : groups) {
				mainWidth = Math.max(mainWidth, group.main().getWidth());
				mainHeight += buttonH + (group.dividerShown() ? DIVIDER_HEIGHT : 0);

				// a submenu is as wide as its widest button, and wraps into columns if it's taller than the screen
				List<Entry> hovers = group.entries.subList(1, group.entries.size());
				if(!hovers.isEmpty()) {
					boolean[] sectionStart = new boolean[hovers.size()];
					for(int i = 0; i < sectionStart.length; i++) {
						sectionStart[i] = hovers.get(i).divider();
					}
					group.hoverWidth = hovers.stream().mapToInt(e -> e.button().getWidth()).max().orElse(0);
					group.columns = MenuGeometry.wrap(sectionStart, buttonH, DIVIDER_HEIGHT, h, BUTTON_PADDING);
					widestSubmenu = Math.max(widestSubmenu, group.columns.count() * group.hoverWidth);
				}
			}

			// Anchor the main column right at the click cursor, clamped using ONLY the main column's bounds
			// (not hidden hover submenus, which can be much taller/wider and previously flung the menu far away).
			int mainX = MenuGeometry.mainX(clickPos.xInt(), mainWidth, widestSubmenu, w, BUTTON_PADDING);
			int y = MenuGeometry.mainY(clickPos.yInt(), mainHeight, h, BUTTON_PADDING);

			submenus.clear();
			dividers.clear();
			for(Group group : groups) {
				if(group.dividerShown()) {
					dividers.add(new Divider(MAIN_COLUMN, new MenuGeometry.Rect(mainX, y, mainWidth, DIVIDER_HEIGHT)));
					y += DIVIDER_HEIGHT;
				}
				group.main().setWidth(mainWidth);
				group.main().setPosition(mainX, y);
				y += buttonH;

				if(group.columns == null) {
					continue;
				}
				// Each group's hover submenu goes next to its main button, flipping left if it hits
				// the right edge and sliding up if it hits the bottom.
				MenuGeometry.Submenu submenu = MenuGeometry.placeSubmenu(
					new MenuGeometry.Rect(mainX, group.main().getY(), mainWidth, buttonH),
					group.columns, group.hoverWidth, w, h, BUTTON_PADDING
				);
				submenus.put(group.id, submenu);
				for(int i = 0; i < group.entries.size() - 1; i++) {
					AbstractButton button = group.entries.get(i + 1).button();
					button.setWidth(group.hoverWidth);
					button.setPosition(submenu.buttonX(i), submenu.buttonY(i));
					if(group.columns.gapAbove()[i]) {
						dividers.add(new Divider(group.id, new MenuGeometry.Rect(button.getX(), button.getY() - DIVIDER_HEIGHT, group.hoverWidth, DIVIDER_HEIGHT)));
					}
				}
			}
		}

		/** A main button and the hover buttons of its submenu. */
		final class Group {
			final int id;
			final ObjectList<Entry> entries = new ObjectArrayList<>();
			/** Whether a line is drawn above this row. */
			boolean divider;
			/** What other mods can find this row by, see {@link ContextMenu#addTo(String)}. */
			@Nullable String name;
			/** The id of the hover button that a click on the main button goes to. */
			@Nullable Component proxy;
			int hoverWidth;
			@Nullable MenuGeometry.Columns columns;

			Group(int id, boolean divider) {
				this.id = id;
				this.divider = divider;
			}

			AbstractButton main() {
				return entries.getFirst().button();
			}

			boolean dividerShown() {
				return divider && groups.getFirst() != this;
			}
		}

		/** A line between two sections, of the main column or of a group's submenu. */
		record Divider(int groupId, MenuGeometry.Rect area) {}

		/**
		 * @param id What the button was registered as, which unlike its message is never decorated or underlined.
		 * @param divider Whether this hover button starts a new section of its submenu.
		 */
		record Entry(Component id, int col, int groupId, AbstractButton button, @NotNull Supplier<Component> tooltipCopyTextSupplier, @Nullable Button.OnPress pressAction, boolean divider) {
			boolean isMain() {
				return col == 0;
			}

			boolean isHover() {
				return col > 0;
			}

			Entry dividing() {
				return new Entry(id, col, groupId, button, tooltipCopyTextSupplier, pressAction, true);
			}
		}
	}
}