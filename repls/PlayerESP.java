import dev.mcrepl.api.ReplMode;
import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.SourceMapping;
import dev.mcrepl.api.Ver;
import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;

/**
 * Installs a red three-dimensional bounding box around every other client-side player.
 * Use `java -jar mcrepl.jar uninstall <pid|+> PlayerESP` to remove it and restore the transformed
 * class.
 */
@ReplTarget(
    versions = "[1.7.10,26.4.1]",
    loaders = "*",
    sides = "client",
    defaultMapping = "feather")
@SourceMapping(value = "mojmap", versions = "[1.14.4,26.4.1]")
@ReplMode("client-main")
public final class PlayerESP {
    private PlayerESP() {}

    public static Object run(Map<String, Object> context) throws Exception {
        return Mixins.install(context, RenderHook.class);
    }

    @Ver(versions = "1.7.10")
    @Mixin(net.minecraft.client.render.world.WorldRenderer.class)
    static final class RenderHook$feather1710 {
        @Inject(method = "renderEntities", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.render.world.WorldRenderer self,
            net.minecraft.entity.living.LivingEntity camera,
            net.minecraft.client.render.Culler culler,
            float partialTick) {
            renderPlayers(camera, partialTick);
        }
    }

    @Ver(versions = "[1.8,1.13.2]")
    @Mixin(net.minecraft.client.render.world.WorldRenderer.class)
    static final class RenderHook$featherEntityCamera {
        @Inject(method = "renderEntities", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.render.world.WorldRenderer self,
            net.minecraft.entity.Entity camera,
            net.minecraft.client.render.Culler culler,
            float partialTick) {
            renderPlayers(camera, partialTick);
        }
    }

    @Ver(versions = "[1.14,1.14.3]")
    @Mixin(net.minecraft.client.render.world.WorldRenderer.class)
    static final class RenderHook$featherCamera {
        @Inject(method = "renderEntities", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.render.world.WorldRenderer self,
            net.minecraft.client.render.Camera camera,
            net.minecraft.client.render.Culler culler,
            float partialTick) {
            renderPlayers(partialTick);
        }
    }

    @Ver(versions = "1.14.4")
    @Mixin(net.minecraft.client.renderer.LevelRenderer.class)
    static final class RenderHook$mojmapClassic {
        @Inject(method = "renderEntities", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.renderer.LevelRenderer self,
            net.minecraft.client.Camera camera,
            net.minecraft.client.renderer.culling.Culler culler,
            float partialTick) {
            renderPlayers(partialTick);
        }
    }

    @Ver(versions = "[1.15,1.21.1]")
    @Mixin(net.minecraft.client.renderer.debug.DebugRenderer.class)
    static final class RenderHook$mojmapPose {
        @Inject(method = "render", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.renderer.debug.DebugRenderer self,
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
            double cameraX,
            double cameraY,
            double cameraZ) {
            renderPlayers(poseStack, buffers, cameraX, cameraY, cameraZ);
        }
    }

    @Ver(versions = "[1.21.2,1.21.8]")
    @Mixin(net.minecraft.client.renderer.debug.DebugRenderer.class)
    static final class RenderHook$mojmapPoseFrustum {
        @Inject(method = "render", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.renderer.debug.DebugRenderer self,
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.client.renderer.culling.Frustum frustum,
            net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
            double cameraX,
            double cameraY,
            double cameraZ) {
            renderPlayers(poseStack, buffers, cameraX, cameraY, cameraZ);
        }
    }

    @Ver(versions = "[1.21.9,1.21.10]")
    @Mixin(net.minecraft.client.renderer.debug.DebugRenderer.class)
    static final class RenderHook$mojmapPosePass {
        @Inject(method = "render", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.renderer.debug.DebugRenderer self,
            com.mojang.blaze3d.vertex.PoseStack poseStack,
            net.minecraft.client.renderer.culling.Frustum frustum,
            net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
            double cameraX,
            double cameraY,
            double cameraZ,
            boolean translucentPass) {
            if (!translucentPass) {
                renderPlayers(poseStack, buffers, cameraX, cameraY, cameraZ);
            }
        }
    }

    @Ver(versions = "[1.21.11,26.4.1]")
    @Mixin(net.minecraft.client.renderer.debug.DebugRenderer.class)
    static final class RenderHook$mojmapGizmos {
        @Inject(method = "emitGizmos", at = @At("TAIL"))
        static void afterRender(
            net.minecraft.client.renderer.debug.DebugRenderer self,
            net.minecraft.client.renderer.culling.Frustum frustum,
            double cameraX,
            double cameraY,
            double cameraZ,
            float partialTick) {
            renderPlayers();
        }
    }

    /**
     * Keeps Minecraft's native line format, shader, batching, and cleanup while changing only
     * depth testing. RenderType still owned its render-state transitions through 1.21.4.
     */
    @Ver(versions = "[1.15,1.21.4]")
    private static final class NoDepthLineType$renderState {
        static final net.minecraft.client.renderer.RenderType INSTANCE = create();

        private static net.minecraft.client.renderer.RenderType create() {
            final net.minecraft.client.renderer.RenderType base =
                net.minecraft.client.renderer.RenderType.lines();
            return new net.minecraft.client.renderer.RenderType(
                "mcrepl_esp_lines",
                base.format(),
                base.mode(),
                base.bufferSize(),
                false,
                false,
                new Runnable() {
                    public void run() {
                        base.setupRenderState();
                        com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
                    }
                },
                new Runnable() {
                    public void run() {
                        base.clearRenderState();
                    }
                }) {};
        }
    }

    /**
     * Since 1.21.5, depth state belongs to the immutable RenderPipeline. Clone the native line
     * pipeline structurally so shader changes remain Mojang-owned, then replace only depth state.
     */
    @Ver(versions = "[1.21.5,1.21.10]")
    private static final class NoDepthLineType$renderPipeline {
        static final net.minecraft.client.renderer.RenderType INSTANCE = create();

        private static net.minecraft.client.renderer.RenderType create() {
            try {
                com.mojang.blaze3d.pipeline.RenderPipeline basePipeline =
                    net.minecraft.client.renderer.RenderPipelines.LINES;
                com.mojang.blaze3d.pipeline.RenderPipeline.Snippet lineSnippet =
                    new com.mojang.blaze3d.pipeline.RenderPipeline.Snippet(
                        Optional.of(basePipeline.getVertexShader()),
                        Optional.of(basePipeline.getFragmentShader()),
                        Optional.of(basePipeline.getShaderDefines()),
                        Optional.of(basePipeline.getSamplers()),
                        Optional.of(basePipeline.getUniforms()),
                        basePipeline.getBlendFunction(),
                        Optional.of(com.mojang.blaze3d.platform.DepthTestFunction.NO_DEPTH_TEST),
                        Optional.of(basePipeline.getPolygonMode()),
                        Optional.of(Boolean.valueOf(basePipeline.isCull())),
                        Optional.of(Boolean.valueOf(basePipeline.isWriteColor())),
                        Optional.of(Boolean.valueOf(basePipeline.isWriteAlpha())),
                        Optional.of(Boolean.FALSE),
                        Optional.of(basePipeline.getColorLogic()),
                        Optional.of(basePipeline.getVertexFormat()),
                        Optional.of(basePipeline.getVertexFormatMode()));
                com.mojang.blaze3d.pipeline.RenderPipeline pipeline =
                    com.mojang.blaze3d.pipeline.RenderPipeline.builder(lineSnippet)
                        .withLocation("pipeline/mcrepl_esp_lines")
                        .build();
                net.minecraft.client.renderer.RenderType baseType =
                    net.minecraft.client.renderer.RenderType.lines();

                // CompositeRenderType is package-private. Select its stable typed constructor
                // and copy its exact state without depending on reflection or mapping names.
                for (Constructor<?> constructor : baseType.getClass().getDeclaredConstructors()) {
                    Class<?>[] parameters = constructor.getParameterTypes();
                    if (parameters.length == 6
                        && parameters[4] == com.mojang.blaze3d.pipeline.RenderPipeline.class) {
                        Object state = null;
                        for (Field field : baseType.getClass().getDeclaredFields()) {
                            if (field.getType() == parameters[5]) {
                                field.setAccessible(true);
                                state = field.get(baseType);
                                break;
                            }
                        }
                        if (state == null) {
                            throw new IllegalStateException("Minecraft line RenderType state not found");
                        }
                        constructor.setAccessible(true);
                        return (net.minecraft.client.renderer.RenderType) constructor.newInstance(
                            "mcrepl_esp_lines",
                            Integer.valueOf(baseType.bufferSize()),
                            Boolean.FALSE,
                            Boolean.FALSE,
                            pipeline,
                            state);
                    }
                }
                throw new IllegalStateException("Minecraft line RenderType constructor not found");
            } catch (ReflectiveOperationException exception) {
                throw new ExceptionInInitializerError(exception);
            }
        }
    }

    @Ver(versions = "1.7.10")
    private static void renderPlayers$feather1710(
        net.minecraft.entity.Entity camera,
        float partialTick) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.world == null || minecraft.player == null) return;
        double cameraX = interpolate(camera.lastX, camera.x, partialTick);
        double cameraY = interpolate(camera.lastY, camera.y, partialTick);
        double cameraZ = interpolate(camera.lastZ, camera.z, partialTick);
        beginClassicLines();
        try {
            for (Object value : minecraft.world.players) {
                net.minecraft.entity.living.player.PlayerEntity player =
                    (net.minecraft.entity.living.player.PlayerEntity) value;
                if (player == minecraft.player) continue;
                net.minecraft.util.math.Box box = player.shape.moved(
                    interpolate(player.lastX, player.x, partialTick) - player.x - cameraX,
                    interpolate(player.lastY, player.y, partialTick) - player.y - cameraY,
                    interpolate(player.lastZ, player.z, partialTick) - player.z - cameraZ);
                emitClassicBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            }
        } finally {
            endClassicLines();
        }
    }

    @Ver(versions = "[1.8,1.13.2]")
    private static void renderPlayers$featherEntityCamera(
        net.minecraft.entity.Entity camera,
        float partialTick) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.world == null || minecraft.player == null) return;
        double cameraX = interpolate(camera.lastX, camera.x, partialTick);
        double cameraY = interpolate(camera.lastY, camera.y, partialTick);
        double cameraZ = interpolate(camera.lastZ, camera.z, partialTick);
        beginClassicLines();
        try {
            for (Object value : minecraft.world.players) {
                net.minecraft.entity.living.player.PlayerEntity player =
                    (net.minecraft.entity.living.player.PlayerEntity) value;
                if (player == minecraft.player) continue;
                net.minecraft.util.math.Box box = player.getShape().moved(
                    interpolate(player.lastX, player.x, partialTick) - player.x - cameraX,
                    interpolate(player.lastY, player.y, partialTick) - player.y - cameraY,
                    interpolate(player.lastZ, player.z, partialTick) - player.z - cameraZ);
                emitClassicBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            }
        } finally {
            endClassicLines();
        }
    }

    @Ver(versions = "[1.14,1.14.3]")
    private static void renderPlayers$featherCamera(float partialTick) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.world == null || minecraft.player == null) return;
        net.minecraft.entity.Entity camera = minecraft.player;
        double cameraX = interpolate(camera.lastX, camera.x, partialTick);
        double cameraY = interpolate(camera.lastY, camera.y, partialTick);
        double cameraZ = interpolate(camera.lastZ, camera.z, partialTick);
        beginClassicLines();
        try {
            for (Object value : minecraft.world.m_82008136()) {
                net.minecraft.entity.living.player.PlayerEntity player =
                    (net.minecraft.entity.living.player.PlayerEntity) value;
                if (player == minecraft.player) continue;
                net.minecraft.util.math.Box box = player.getShape().moved(
                    interpolate(player.lastX, player.x, partialTick) - player.x - cameraX,
                    interpolate(player.lastY, player.y, partialTick) - player.y - cameraY,
                    interpolate(player.lastZ, player.z, partialTick) - player.z - cameraZ);
                emitClassicBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            }
        } finally {
            endClassicLines();
        }
    }

    @Ver(versions = "1.14.4")
    private static void renderPlayers$mojmapClassic(float partialTick) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        net.minecraft.world.entity.Entity camera = minecraft.player;
        double cameraX = interpolate(camera.xOld, camera.x, partialTick);
        double cameraY = interpolate(camera.yOld, camera.y, partialTick);
        double cameraZ = interpolate(camera.zOld, camera.z, partialTick);
        beginClassicLines();
        try {
            for (net.minecraft.world.entity.player.Player player : minecraft.level.players()) {
                if (player == minecraft.player) continue;
                net.minecraft.world.phys.AABB box = player.getBoundingBox().move(
                    interpolate(player.xOld, player.x, partialTick) - player.x - cameraX,
                    interpolate(player.yOld, player.y, partialTick) - player.y - cameraY,
                    interpolate(player.zOld, player.z, partialTick) - player.z - cameraZ);
                emitClassicBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            }
        } finally {
            endClassicLines();
        }
    }

    @Ver(versions = "[1.15,1.21.1]")
    private static void renderPlayers$mojmapLevelLines(
        com.mojang.blaze3d.vertex.PoseStack poseStack,
        net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
        double cameraX,
        double cameraY,
        double cameraZ) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        com.mojang.blaze3d.vertex.VertexConsumer lines =
            buffers.getBuffer(NoDepthLineType.INSTANCE);
        for (net.minecraft.world.entity.player.Player player : minecraft.level.players()) {
            if (player == minecraft.player) continue;
            net.minecraft.client.renderer.LevelRenderer.renderLineBox(
                poseStack,
                lines,
                player.getBoundingBox().move(-cameraX, -cameraY, -cameraZ),
                1.0F, 0.15F, 0.15F, 1.0F);
        }
    }

    @Ver(versions = "[1.21.2,1.21.8]")
    private static void renderPlayers$mojmapShapeLines(
        com.mojang.blaze3d.vertex.PoseStack poseStack,
        net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
        double cameraX,
        double cameraY,
        double cameraZ) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        com.mojang.blaze3d.vertex.VertexConsumer lines =
            buffers.getBuffer(NoDepthLineType.INSTANCE);
        for (net.minecraft.world.entity.player.Player player : minecraft.level.players()) {
            if (player == minecraft.player) continue;
            net.minecraft.client.renderer.ShapeRenderer.renderLineBox(
                poseStack,
                lines,
                player.getBoundingBox().move(-cameraX, -cameraY, -cameraZ),
                1.0F, 0.15F, 0.15F, 1.0F);
        }
    }

    @Ver(versions = "[1.21.9,1.21.10]")
    private static void renderPlayers$mojmapShapePoseLines(
        com.mojang.blaze3d.vertex.PoseStack poseStack,
        net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
        double cameraX,
        double cameraY,
        double cameraZ) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        com.mojang.blaze3d.vertex.VertexConsumer lines =
            buffers.getBuffer(NoDepthLineType.INSTANCE);
        for (net.minecraft.world.entity.player.Player player : minecraft.level.players()) {
            if (player == minecraft.player) continue;
            net.minecraft.client.renderer.ShapeRenderer.renderLineBox(
                poseStack.last(),
                lines,
                player.getBoundingBox().move(-cameraX, -cameraY, -cameraZ),
                1.0F, 0.15F, 0.15F, 1.0F);
        }
    }

    @Ver(versions = "[1.21.11,26.4.1]")
    private static void renderPlayers$mojmapGizmos() {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        net.minecraft.gizmos.GizmoStyle style = net.minecraft.gizmos.GizmoStyle.stroke(0xFFFF2626, 2.0F);
        for (net.minecraft.world.entity.player.Player player : minecraft.level.players()) {
            if (player == minecraft.player) continue;
            net.minecraft.gizmos.Gizmos.cuboid(player.getBoundingBox(), style).setAlwaysOnTop();
        }
    }

    @Ver(versions = "[1.7.10,1.14.4]")
    private static double interpolate(double previous, double current, float partialTick) {
        return previous + (current - previous) * partialTick;
    }

    @Ver(versions = "[1.7.10,1.14.4]")
    private static void beginClassicLines() {
        org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ALL_ATTRIB_BITS);
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
        org.lwjgl.opengl.GL11.glDepthMask(false);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        org.lwjgl.opengl.GL11.glBlendFunc(
            org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
            org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        org.lwjgl.opengl.GL11.glLineWidth(2.0F);
        org.lwjgl.opengl.GL11.glColor4f(1.0F, 0.15F, 0.15F, 1.0F);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
    }

    @Ver(versions = "[1.7.10,1.14.4]")
    private static void endClassicLines() {
        org.lwjgl.opengl.GL11.glEnd();
        org.lwjgl.opengl.GL11.glPopAttrib();
    }

    @Ver(versions = "[1.7.10,1.14.4]")
    private static void emitClassicBox(
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ) {
        edge(minX, minY, minZ, maxX, minY, minZ);
        edge(maxX, minY, minZ, maxX, minY, maxZ);
        edge(maxX, minY, maxZ, minX, minY, maxZ);
        edge(minX, minY, maxZ, minX, minY, minZ);
        edge(minX, maxY, minZ, maxX, maxY, minZ);
        edge(maxX, maxY, minZ, maxX, maxY, maxZ);
        edge(maxX, maxY, maxZ, minX, maxY, maxZ);
        edge(minX, maxY, maxZ, minX, maxY, minZ);
        edge(minX, minY, minZ, minX, maxY, minZ);
        edge(maxX, minY, minZ, maxX, maxY, minZ);
        edge(maxX, minY, maxZ, maxX, maxY, maxZ);
        edge(minX, minY, maxZ, minX, maxY, maxZ);
    }

    @Ver(versions = "[1.7.10,1.14.4]")
    private static void edge(
        double fromX, double fromY, double fromZ,
        double toX, double toY, double toZ) {
        org.lwjgl.opengl.GL11.glVertex3d(fromX, fromY, fromZ);
        org.lwjgl.opengl.GL11.glVertex3d(toX, toY, toZ);
    }
}
