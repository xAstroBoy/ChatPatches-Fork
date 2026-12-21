package obro1961.chatpatches.compat;

import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import obro1961.chatpatches.config.Config;

import java.nio.file.Path;

/**
 * Loader abstraction (Forge 26.3 / 26.4 implementation).
 */
public final class LoaderPlatform {
    public static final String HELP_PREFIX = "text.chatpatches.help.";
    public static final String DESCRIPTION_PREFIX = "text.chatpatches.desc.";

    private LoaderPlatform() {}

    public static Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    public static Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    public static boolean isModLoaded(String modId) {
        try {
            return ModList.isLoaded(modId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Config createConfig() {
        return Config.DEFAULTS;
    }

    public static Config resetConfig(Config current) {
        return Config.DEFAULTS;
    }
}
