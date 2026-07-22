import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.SourceMapping;
import dev.mcrepl.api.Ver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MinecraftClient;

/**
 * Grants the local player permission to start flying without sending an abilities packet.
 * Run this on the client main thread. A later server abilities update may revoke the permission.
 */
@ReplTarget(
    versions = "[1.7.10,26.2]",
    loaders = "*",
    sides = "client",
    defaultMapping = "mcp")
// Official names exist for every catalogued loader target from 1.14.4 onward.
@SourceMapping(value = "mojmap", versions = "[1.14.4,26.2]")
// These old Vanilla releases have exact Feather profiles but no exact MCP profile.
@SourceMapping(value = "feather", versions = "[1.8.1,1.8.7]", loaders = "vanilla")
@SourceMapping(value = "feather", versions = "1.9.1", loaders = "vanilla")
@SourceMapping(value = "feather", versions = "1.9.3", loaders = "vanilla")
@SourceMapping(value = "feather", versions = "[1.10,1.10.1]", loaders = "vanilla")
// Legacy Fabric has the same 1.8.1-1.8.7 gap in its cross-loader MCP routes.
@SourceMapping(value = "yarn", versions = "[1.8.1,1.8.7]", loaders = "legacy-fabric")
// Yarn supplies complete friendly names for the 1.14/1.14.1 Vanilla and Fabric targets.
@SourceMapping(value = "yarn", versions = "[1.14,1.14.1]", loaders = {"vanilla", "fabric"})
public final class EnableFlight {
    private EnableFlight() {}

    public static String run() {
        if (!enableFlight()) {
            return "No client player is currently available";
        }
        return "Client flight enabled until the next server ability sync";
    }

    @Ver(versions = "[1.7.10,1.8]")
    private static boolean enableFlight$mcpEarly() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) return false;
        minecraft.thePlayer.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.8.1,1.8.7]", loaders = "vanilla")
    private static boolean enableFlight$feather18() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "[1.8.1,1.8.7]", loaders = "legacy-fabric")
    private static boolean enableFlight$yarn18() {
        MinecraftClient minecraft = MinecraftClient.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.8.8,1.9]")
    private static boolean enableFlight$mcp18To19() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) return false;
        minecraft.thePlayer.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "1.9.1", loaders = "vanilla")
    private static boolean enableFlight$feather191() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "1.9.2")
    private static boolean enableFlight$mcp192() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) return false;
        minecraft.thePlayer.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "1.9.3", loaders = "vanilla")
    private static boolean enableFlight$feather193() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "1.9.4")
    private static boolean enableFlight$mcp194() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) return false;
        minecraft.thePlayer.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.10,1.10.1]", loaders = "vanilla")
    private static boolean enableFlight$feather110() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.canFly = true;
        return true;
    }

    @Ver(versions = "[1.10.2,1.12.2]")
    private static boolean enableFlight$mcpClassic() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.player == null) return false;
        minecraft.player.capabilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.13,1.13.2]")
    private static boolean enableFlight$mcpFlattening() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.14,1.14.1]")
    private static boolean enableFlight$yarn114() {
        MinecraftClient minecraft = MinecraftClient.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.14.2,1.14.3]")
    private static boolean enableFlight$mcpNamedFields() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.allowFlying = true;
        return true;
    }

    @Ver(versions = "[1.14.4,1.16.5]")
    private static boolean enableFlight$mojmapClassic() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.abilities.mayfly = true;
        return true;
    }

    @Ver(versions = "[1.17,26.2]")
    private static boolean enableFlight$mojmapModern() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        minecraft.player.getAbilities().mayfly = true;
        return true;
    }
}
