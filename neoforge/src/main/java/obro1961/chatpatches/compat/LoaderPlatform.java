package obro1961.chatpatches.compat;

import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import obro1961.chatpatches.config.Config;
import obro1961.chatpatches.config.YaclConfig;

import java.nio.file.Path;

/**
 * Loader abstraction (NeoForge 26.3 / 26.4 implementation).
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

    public static boolean isDevelopmentEnvironment() {
        return !FMLEnvironment.isProduction();
    }

    public static boolean isModLoaded(String modId) {
        return ModList.get() != null && ModList.get().isLoaded(modId);
    }

    public static Config createConfig() {
        return isModLoaded("yet_another_config_lib_v3") ? new YaclConfig() : Config.DEFAULTS;
    }

    public static Config resetConfig(Config current) {
        return (current instanceof YaclConfig) ? new YaclConfig() : Config.DEFAULTS;
    }
}
