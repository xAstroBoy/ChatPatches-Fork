package obro1961.chatpatches.compat;

import net.fabricmc.loader.api.FabricLoader;
import obro1961.chatpatches.config.Config;
import obro1961.chatpatches.config.YaclConfig;

import java.nio.file.Path;

/**
 * Loader abstraction (Fabric implementation).
 * NeoForge and Forge subprojects replace this class with their native equivalents.
 */
public final class LoaderPlatform {
    public static final String HELP_PREFIX = "text.chatpatches.help.";
    public static final String DESCRIPTION_PREFIX = "text.chatpatches.desc.";

    private LoaderPlatform() {}

    public static Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    public static Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

    public static boolean isDevelopmentEnvironment() {
        return FabricLoader.getInstance().isDevelopmentEnvironment();
    }

    public static boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
    }

    public static Config createConfig() {
        boolean accessibleInGame = isModLoaded("modmenu") || (isModLoaded("catalogue") && isModLoaded("menulogue"));
        return accessibleInGame ? new YaclConfig() : Config.DEFAULTS;
    }

    public static Config resetConfig(Config current) {
        return (current instanceof YaclConfig) ? new YaclConfig() : Config.DEFAULTS;
    }
}
