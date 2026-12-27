package obro1961.chatpatches;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import obro1961.chatpatches.config.Config;
import obro1961.chatpatches.util.TextUtil;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

import static obro1961.chatpatches.util.TextUtil.asText;

@Mod(value = ChatPatches.MOD_ID, dist = Dist.CLIENT)
public class ChatPatches {
    public static final String MOD_ID = "chatpatches";
    public static final Logger LOGGER = LoggerFactory.getLogger("Chat Patches");

    public static Config config = Config.initialize();

    public static Identifier id(String path) {
        return Identifier.tryBuild(MOD_ID, path);
    }

    public ChatPatches(ModContainer container) {
        // enables the "Config" button in NeoForge's mod list
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> config.getConfigScreen(parent));

        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> ChatLog.serialize());
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post e) -> ChatLog.saveIfPaused(e.getScreen()));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> {
            if (Minecraft.getInstance().level != null) {
                ChatLog.tickSaveCounter();
            }
        });

        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> {
            ChatLog.load(false);
            try {
                boolean saveChatDrafts = Minecraft.getInstance().options.saveChatDrafts().get();
                if (config.onlyInvasiveDrafting != saveChatDrafts) {
                    config.onlyInvasiveDrafting = saveChatDrafts;
                }
            } catch (Exception ignored) {
            }
            config.sendBoundaryLine();
            ChatLog.hideRecentMessages();
        });

        LOGGER.info("Finished Chat Patches (NeoForge) setup!");
    }

    public static String getBracedCaller(boolean skipExtraFrame) {
        StackWalker walker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
        StackWalker.StackFrame caller = walker.walk(frames -> frames.skip(skipExtraFrame ? 2 : 1).findFirst().orElseThrow());
        String clazz = caller.getDeclaringClass().getSimpleName();
        String method = caller.getMethodName();
        String lambda = method.startsWith("lambda$") ? String.format("(->%s)", method.substring(method.lastIndexOf("$") + 1)) : "";

        if (clazz.isEmpty()) {
            Class<?> callingClass = caller.getDeclaringClass();
            if (callingClass.isAnonymousClass()) {
                clazz = "<anonymous>";
            } else if (callingClass.isHidden()) {
                clazz = "<hidden>";
            } else {
                clazz = "<unnamed>";
            }
        }

        if (method.startsWith("lambda$static$")) {
            method = "<static_init>";
        } else if (!lambda.isEmpty()) {
            method = method.substring(7, method.lastIndexOf("$"));
        }

        return String.format("[%s.%s%s]", clazz, method, lambda);
    }

    public static void logReportMsg(@NotNull Throwable error) {
        String message = getBracedCaller(true) + " /!\\ Please report this error on GitHub with the full log file attached! /!\\";
        LOGGER.error(message, error);
    }

    public static void logDuration(long start, long threshold) {
        double duration = (double) (System.currentTimeMillis() - start) / 1000;
        double max = (double) threshold / 1000;
        String caller = getBracedCaller(true);
        if (duration >= max) {
            LOGGER.warn("{} Took {} seconds, but should've taken less than {}s.", caller, duration, max);
        } else {
            LOGGER.info("{} Took {} seconds", caller, duration);
        }
    }

    public static CompletableFuture<Void> executeIoTask(Runnable task) {
        final var IO_POOL = Util.ioPool();
        return CompletableFuture.runAsync(task, IO_POOL).exceptionallyAsync(e -> {
            logReportMsg(e);
            return null;
        }, IO_POOL);
    }

    private static void pushToast(boolean error, Object header, Object description) {
        final int MAX_LEN = 60;
        MutableComponent head = TextUtil.truncate(asText(header), MAX_LEN);
        MutableComponent desc = TextUtil.truncate(asText(description), MAX_LEN);

        if (!head.equals(asText(header))) {
            head.append(CommonComponents.ELLIPSIS.copy().withStyle(ChatFormatting.GRAY));
        }
        if (!desc.equals(asText(description))) {
            desc.append(CommonComponents.ELLIPSIS.copy().withStyle(ChatFormatting.GRAY));
        }

        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> SystemToast.add(
                mc.gui.toastManager(),
                error ? SystemToast.SystemToastId.PACK_LOAD_FAILURE : SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                head,
                desc
        ));
    }

    public static void pushErrorToast(Object header, Object description) {
        pushToast(true, header, description);
    }

    public static void pushInfoToast(Object header, Object description) {
        pushToast(false, header, description);
    }
}
