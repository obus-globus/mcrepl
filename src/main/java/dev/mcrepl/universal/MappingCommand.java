package dev.mcrepl.universal;

import java.io.File;

/** Implements the read-only mapping catalog CLI. */
final class MappingCommand {
    private MappingCommand() {}

    static void usage() {
        System.out.println("Usage: java -jar mcrepl.jar mappings status [options]");
        System.out.println();
        System.out.println("Print the provider-owned mapping catalog and dynamic Vanilla policy as JSON.");
        System.out.println("This command is read-only and does not attach to a game.");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --minecraft=<version>  Filter or inspect one exact Minecraft version.");
        System.out.println("  --loader=<loader>      vanilla|fabric|legacy-fabric|forge|neoforge");
        System.out.println("  --cache=<directory>    Artifact cache directory.");
        System.out.println("  --offline              Forbid metadata downloads.");
        System.out.println("  --refresh              Refresh remote metadata; conflicts with --offline.");
    }

    static void run(String[] arguments) throws Exception {
        if (arguments.length < 1 || !"status".equals(arguments[0])) {
            throw new IllegalArgumentException("mappings requires: status [options]");
        }
        String minecraftVersion = null;
        String loader = null;
        File cache = null;
        boolean offline = false;
        boolean refresh = false;
        for (int index = 1; index < arguments.length; index++) {
            String argument = arguments[index];
            if (argument.startsWith("--minecraft=")) {
                minecraftVersion = argument.substring("--minecraft=".length());
            } else if (argument.startsWith("--loader=")) {
                loader = argument.substring("--loader=".length());
            } else if (argument.startsWith("--cache=")) {
                cache = new File(argument.substring("--cache=".length())).getCanonicalFile();
            } else if ("--offline".equals(argument)) {
                offline = true;
            } else if ("--refresh".equals(argument)) {
                refresh = true;
            } else {
                throw new IllegalArgumentException("unknown mappings option: " + argument);
            }
        }
        if (offline && refresh) {
            throw new IllegalArgumentException("--offline and --refresh cannot be used together");
        }
        System.out.println(Json.encode(MappingCatalog.status(
            minecraftVersion, loader, cache, offline, refresh)));
    }
}
