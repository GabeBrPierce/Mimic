package com.mimic.rec;

import com.mimic.mixin.MouseHandlerAccessor;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mimic.task.Progress;
import com.mimic.task.Task;
import com.mimic.ui.MimicScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.sounds.SoundSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Owns the one active episode (a single attempt at a single task) and turns everything the player
 * does and perceives into JSON lines. Two kinds of record:
 *
 *  - Raw input events (key / char / mouse button / mouse move / scroll), stamped with a
 *    microsecond-resolution "t" (ms since episode start) the instant they arrive from SDL, so
 *    timing and mouse curves are preserved at full resolution, not quantized to 20 Hz ticks.
 *  - One "tick" record per client tick with the player's state, what they're looking at and the
 *    resolved movement input, plus change-only records (inventory, open-menu contents, effects,
 *    nearby blocks, nearby entities, environment) so the file stays small.
 *
 * Everything here runs on the client thread; EpisodeWriter does the disk work.
 */
public final class Recorder {

    public static final int SCHEMA = 1;
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static EpisodeWriter writer;
    private static Task task;
    private static long startNanos;
    private static long startWallMs;
    private static long tickCount;
    private static int markers;
    private static String stem;

    // change-detection state
    private static String lastInvSig;
    private static String lastMenuSig;
    private static String lastEffectsSig;
    private static String lastEnvSig;
    private static BlockPos lastGridPos;
    private static String lastScreen = "";
    private static float lastHealth = -1;

    // always-on rolling chat history so each episode header knows what was said before it started
    private static final Deque<JsonObject> CHAT_HISTORY = new ArrayDeque<>();
    private static final int CHAT_HISTORY_MAX = 100;

    private Recorder() {}

    // ------------------------------------------------------------------ lifecycle

    public static boolean active() {
        return writer != null;
    }

    public static Task task() {
        return task;
    }

    public static long elapsedMs() {
        return active() ? (System.nanoTime() - startNanos) / 1_000_000 : 0;
    }

    public static int markers() {
        return markers;
    }

    public static Path dataDir() {
        return FabricLoader.getInstance().getGameDir().resolve("mimic-data");
    }

    public static void start(Task t) {
        if (active()) end("interrupted", "new task started");
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        String safeId = t.id.replaceAll("[^A-Za-z0-9_-]", "_");
        stem = LocalDateTime.now().format(FILE_TS) + "_" + safeId;
        try {
            writer = new EpisodeWriter(dataDir().resolve("episodes").resolve(stem + ".partial.jsonl.gz"));
        } catch (IOException e) {
            System.err.println("[mimic] could not open episode file: " + e);
            writer = null;
            return;
        }
        task = t;
        startNanos = System.nanoTime();
        startWallMs = System.currentTimeMillis();
        tickCount = 0;
        markers = 0;
        lastInvSig = lastMenuSig = lastEffectsSig = lastEnvSig = null;
        lastGridPos = null;
        lastScreen = "";
        lastHealth = -1;

        writer.write(header(mc).toString());
        // Full initial state immediately, so the first tick has context even for change-only streams.
        tick(mc);
    }

    /** @param outcome success | fail | abort | interrupted | discard */
    public static void end(String outcome, String note) {
        if (!active()) return;
        JsonObject o = new JsonObject();
        o.addProperty("type", "end");
        o.addProperty("t", nowMs());
        o.addProperty("tick", tickCount);
        o.addProperty("outcome", outcome);
        if (note != null && !note.isBlank()) o.addProperty("note", note);
        o.addProperty("durationMs", elapsedMs());
        o.addProperty("markers", markers);
        writer.write(o.toString());

        EpisodeWriter w = writer;
        Task t = task;
        writer = null;
        task = null;
        w.close();

        try {
            if ("discard".equals(outcome)) {
                Files.deleteIfExists(w.file());
            } else {
                Path dest = w.file().resolveSibling(stem + "_" + outcome + ".jsonl.gz");
                Files.move(w.file(), dest, StandardCopyOption.REPLACE_EXISTING);
                if ("success".equals(outcome) && t != null) Progress.increment(t.id);
            }
        } catch (IOException e) {
            System.err.println("[mimic] could not finalize episode file: " + e);
        }
    }

    public static void marker(String label) {
        if (!active()) return;
        markers++;
        JsonObject o = ev("marker");
        o.addProperty("n", markers);
        if (label != null) o.addProperty("label", label);
        emit(o);
    }

    // ------------------------------------------------------------------ event plumbing

    private static double nowMs() {
        return Math.round((System.nanoTime() - startNanos) / 1000.0) / 1000.0;
    }

    private static JsonObject ev(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("t", nowMs());
        o.addProperty("tick", tickCount);
        return o;
    }

    private static void emit(JsonObject o) {
        if (writer != null) writer.write(o.toString());
    }

    /** True while one of Mimic's own menus is open -- that input is about running the recorder, not playing. */
    private static boolean ownUiOpen() {
        return Minecraft.getInstance().gui.screen() instanceof MimicScreen;
    }

    // ------------------------------------------------------------------ raw input (from mixins)

    private static List<KeyMapping> ownKeys = List.of();

    public static void setOwnKeys(List<KeyMapping> keys) {
        ownKeys = keys;
    }

    public static void onKey(int action, KeyEvent e) {
        if (!active() || ownUiOpen()) return;
        for (KeyMapping k : ownKeys) if (k.matches(e)) return;
        JsonObject o = ev("key");
        o.addProperty("a", action); // 0 release, 1 press, 2 repeat
        o.addProperty("k", e.key());
        o.addProperty("sc", e.keycode());
        o.addProperty("m", e.modifiers());
        String name = InputConstants.getKey(e).getName();
        o.addProperty("name", name);
        JsonArray binds = null;
        for (KeyMapping km : Minecraft.getInstance().options.keyMappings) {
            if (km.saveString().equals(name)) {
                if (binds == null) binds = new JsonArray();
                binds.add(km.getName());
            }
        }
        if (binds != null) o.add("binds", binds);
        emit(o);
    }

    public static void onChar(CharacterEvent e) {
        if (!active() || ownUiOpen()) return;
        JsonObject o = ev("char");
        o.addProperty("c", e.codepointAsString());
        emit(o);
    }

    public static void onMouseButton(MouseButtonInfo info, int action) {
        if (!active() || ownUiOpen()) return;
        Minecraft mc = Minecraft.getInstance();
        JsonObject o = ev("mbtn");
        o.addProperty("a", action);
        o.addProperty("b", info.button());
        o.addProperty("m", info.modifiers());
        o.addProperty("x", J.r(((MouseHandlerAccessor) mc.mouseHandler).mimic$xpos(), 1));
        o.addProperty("y", J.r(((MouseHandlerAccessor) mc.mouseHandler).mimic$ypos(), 1));
        MouseButtonEvent mbe = new MouseButtonEvent(((MouseHandlerAccessor) mc.mouseHandler).mimic$xpos(), ((MouseHandlerAccessor) mc.mouseHandler).mimic$ypos(), info);
        JsonArray binds = null;
        for (KeyMapping km : mc.options.keyMappings) {
            if (km.matchesMouse(mbe)) {
                if (binds == null) binds = new JsonArray();
                binds.add(km.getName());
            }
        }
        if (binds != null) o.add("binds", binds);
        emit(o);
    }

    /** Hand-built string: this fires up to ~1000x/second with a high-polling-rate mouse. */
    public static void onMouseMove(double x, double y, double dx, double dy) {
        if (!active() || ownUiOpen()) return;
        Minecraft mc = Minecraft.getInstance();
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"type\":\"mmove\",\"t\":").append(nowMs())
                .append(",\"tick\":").append(tickCount)
                .append(",\"x\":").append(J.r(x, 2))
                .append(",\"y\":").append(J.r(y, 2))
                .append(",\"dx\":").append(J.r(dx, 3))
                .append(",\"dy\":").append(J.r(dy, 3))
                .append(",\"g\":").append(mc.mouseHandler.isMouseGrabbed() ? 1 : 0)
                .append('}');
        writer.write(sb.toString());
    }

    public static void onScroll(double xoff, double yoff) {
        if (!active() || ownUiOpen()) return;
        JsonObject o = ev("scroll");
        o.addProperty("dx", xoff);
        o.addProperty("dy", yoff);
        emit(o);
    }

    public static void onSlotClick(AbstractContainerMenu menu, Slot slot, int slotId, int button, ContainerInput type) {
        if (!active()) return;
        JsonObject o = ev("slot_click");
        o.addProperty("slot", slotId);
        o.addProperty("button", button);
        o.addProperty("mode", type.name());
        o.addProperty("menu", menu.getClass().getSimpleName());
        if (slot != null) {
            o.addProperty("container", slot.container.getClass().getSimpleName());
            o.addProperty("containerSlot", slot.getContainerSlot());
            JsonObject item = J.item(slot.getItem());
            if (item != null) o.add("item", item);
        }
        JsonObject carried = J.item(menu.getCarried());
        if (carried != null) o.add("carried", carried);
        emit(o);
    }

    // ------------------------------------------------------------------ chat / sound / actions (from Fabric events)

    public static void onChatSent(String msg, boolean command) {
        if (!active()) return;
        JsonObject o = ev(command ? "cmd_send" : "chat_send");
        o.addProperty("text", command ? "/" + msg : msg);
        emit(o);
    }

    public static void onChatReceived(String sender, String text, boolean overlay) {
        JsonObject h = new JsonObject();
        h.addProperty("ms", System.currentTimeMillis());
        if (sender != null) h.addProperty("from", sender);
        h.addProperty("text", text);
        if (!overlay) {
            CHAT_HISTORY.addLast(h);
            while (CHAT_HISTORY.size() > CHAT_HISTORY_MAX) CHAT_HISTORY.removeFirst();
        }
        if (!active()) return;
        JsonObject o = ev(overlay ? "actionbar" : "chat_recv");
        if (sender != null) o.addProperty("from", sender);
        o.addProperty("text", text);
        emit(o);
    }

    public static void onSound(SoundInstance s) {
        if (!active()) return;
        if (s.getSource() == SoundSource.MUSIC || s.getSource() == SoundSource.RECORDS) return;
        JsonObject o = ev("sound");
        o.addProperty("id", s.getIdentifier().toString());
        o.addProperty("src", s.getSource().name());
        if (!s.isRelative()) {
            JsonArray p = new JsonArray(3);
            p.add(J.r(s.getX(), 1));
            p.add(J.r(s.getY(), 1));
            p.add(J.r(s.getZ(), 1));
            o.add("pos", p);
        }
        o.addProperty("vol", J.r(s.getVolume(), 2));
        emit(o);
    }

    /** attack_block / use_block / use_item / attack_entity / use_entity / broke_block. */
    public static void onAction(String kind, BlockPos pos, String face, String what, Entity target, String hand) {
        if (!active()) return;
        JsonObject o = ev("act");
        o.addProperty("kind", kind);
        if (hand != null) o.addProperty("hand", hand);
        if (pos != null) o.add("pos", J.pos(pos));
        if (face != null) o.addProperty("face", face);
        if (what != null) o.addProperty("what", what);
        if (target != null) {
            o.addProperty("eid", target.getId());
            o.addProperty("etype", EntityType.getKey(target.getType()).toString());
        }
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            JsonObject held = J.item(p.getMainHandItem());
            if (held != null) o.add("held", held);
        }
        emit(o);
    }

    // ------------------------------------------------------------------ per-tick snapshot

    public static void onClientTick(Minecraft mc) {
        if (!active()) return;
        if (mc.player == null || mc.level == null) {
            end("interrupted", "left world");
            return;
        }
        tickCount++;
        tick(mc);
    }

    private static void tick(Minecraft mc) {
        LocalPlayer p = mc.player;
        Level level = mc.level;
        if (p == null || level == null) return;

        screenChange(mc);

        JsonObject o = ev("tick");
        // Marks ticks where Mimic's own controller was driving, so training data can exclude (or evaluate) them.
        if (com.mimic.nav.Navigator.active() || com.mimic.motion.HumanLook.busy()) o.addProperty("bot", 1);
        o.add("pos", J.vec(p.position(), 3));
        o.add("vel", J.vec(p.getDeltaMovement(), 4));
        o.addProperty("yaw", J.r(p.getYRot(), 2));
        o.addProperty("pitch", J.r(p.getXRot(), 2));
        o.addProperty("ground", p.onGround());

        var in = p.input.keyPresses;
        int keys = (in.forward() ? 1 : 0) | (in.backward() ? 2 : 0) | (in.left() ? 4 : 0) | (in.right() ? 8 : 0)
                | (in.jump() ? 16 : 0) | (in.shift() ? 32 : 0) | (in.sprint() ? 64 : 0)
                | (mc.options.keyAttack.isDown() ? 128 : 0) | (mc.options.keyUse.isDown() ? 256 : 0);
        o.addProperty("in", keys);

        int flags = (p.isSprinting() ? 1 : 0) | (p.isShiftKeyDown() ? 2 : 0) | (p.isSwimming() ? 4 : 0)
                | (p.isInWater() ? 8 : 0) | (p.getAbilities().flying ? 16 : 0) | (p.isOnFire() ? 32 : 0)
                | (p.isUsingItem() ? 64 : 0) | (p.isBlocking() ? 128 : 0) | (p.isPassenger() ? 256 : 0)
                | (mc.isPaused() ? 512 : 0);
        o.addProperty("st", flags);

        o.addProperty("hp", J.r(p.getHealth(), 1));
        o.addProperty("food", p.getFoodData().getFoodLevel());
        o.addProperty("sat", J.r(p.getFoodData().getSaturationLevel(), 1));
        o.addProperty("air", p.getAirSupply());
        o.addProperty("xp", p.experienceLevel);
        o.addProperty("armor", p.getArmorValue());
        o.addProperty("slot", p.getInventory().getSelectedSlot());
        if (p.fallDistance > 0) o.addProperty("fall", J.r(p.fallDistance, 2));
        if (p.hurtTime > 0) o.addProperty("hurt", p.hurtTime);
        Screen screen = mc.gui.screen();
        if (screen != null) o.addProperty("screen", screen.getClass().getSimpleName());
        JsonObject look = look(mc);
        if (look != null) o.add("look", look);
        emit(o);

        if (lastHealth >= 0 && p.getHealth() < lastHealth) {
            JsonObject h = ev("damage");
            h.addProperty("amount", J.r(lastHealth - p.getHealth(), 2));
            h.addProperty("hp", J.r(p.getHealth(), 1));
            emit(h);
        }
        lastHealth = p.getHealth();

        inventory(p);
        menu(mc);
        effects(p);
        if (tickCount % 20 == 0) env(mc, p);
        if (tickCount % 5 == 0) entities(p, level);
        grid(p, level);
    }

    private static JsonObject look(Minecraft mc) {
        HitResult hit = mc.hitResult;
        if (hit == null || hit.getType() == HitResult.Type.MISS) return null;
        JsonObject o = new JsonObject();
        if (hit instanceof BlockHitResult bh) {
            o.addProperty("k", "block");
            o.add("pos", J.pos(bh.getBlockPos()));
            o.addProperty("face", bh.getDirection().getName());
            o.addProperty("block", BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(bh.getBlockPos()).getBlock()).toString());
        } else if (hit instanceof EntityHitResult eh) {
            o.addProperty("k", "entity");
            o.addProperty("eid", eh.getEntity().getId());
            o.addProperty("etype", EntityType.getKey(eh.getEntity().getType()).toString());
        }
        o.addProperty("dist", J.r(hit.getLocation().distanceTo(mc.player.getEyePosition()), 2));
        return o;
    }

    private static void screenChange(Minecraft mc) {
        Screen s = mc.gui.screen();
        String name = s == null ? "" : s.getClass().getName();
        if (name.equals(lastScreen)) return;
        lastScreen = name;
        lastMenuSig = null;
        JsonObject o = ev("screen");
        if (s == null) {
            o.addProperty("open", false);
        } else {
            o.addProperty("open", true);
            o.addProperty("cls", s.getClass().getSimpleName());
            o.addProperty("title", s.getTitle().getString());
            o.addProperty("pause", s.isPauseScreen());
            o.addProperty("gw", mc.getWindow().getGuiScaledWidth());
            o.addProperty("gh", mc.getWindow().getGuiScaledHeight());
        }
        emit(o);
    }

    private static void inventory(LocalPlayer p) {
        Inventory inv = p.getInventory();
        StringBuilder sig = new StringBuilder(512);
        for (int i = 0; i < inv.getContainerSize(); i++) sig.append(J.sig(inv.getItem(i))).append('|');
        String s = sig.toString();
        if (s.equals(lastInvSig)) return;
        lastInvSig = s;
        JsonObject o = ev("inv");
        JsonObject slots = new JsonObject();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            JsonObject item = J.item(inv.getItem(i));
            if (item != null) slots.add(Integer.toString(i), item);
        }
        o.add("slots", slots);
        emit(o);
    }

    /** Contents of whatever non-player-inventory menu is open (chest, furnace, crafting table...), on change. */
    private static void menu(Minecraft mc) {
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> acs)) return;
        AbstractContainerMenu menu = acs.getMenu();
        StringBuilder sig = new StringBuilder(512);
        for (Slot slot : menu.slots) sig.append(J.sig(slot.getItem())).append('|');
        sig.append("C").append(J.sig(menu.getCarried()));
        String s = sig.toString();
        if (s.equals(lastMenuSig)) return;
        lastMenuSig = s;
        JsonObject o = ev("menu");
        o.addProperty("menu", menu.getClass().getSimpleName());
        o.addProperty("id", menu.containerId);
        JsonObject slots = new JsonObject();
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            JsonObject item = J.item(slot.getItem());
            if (item == null) continue;
            item.addProperty("c", slot.container == mc.player.getInventory() ? "inv" : "ctr");
            slots.add(Integer.toString(i), item);
        }
        o.add("slots", slots);
        o.addProperty("size", menu.slots.size());
        JsonObject carried = J.item(menu.getCarried());
        if (carried != null) o.add("carried", carried);
        emit(o);
    }

    private static void effects(LocalPlayer p) {
        StringBuilder sig = new StringBuilder();
        for (MobEffectInstance e : p.getActiveEffects()) sig.append(e.getEffect().getRegisteredName()).append(e.getAmplifier()).append(';');
        String s = sig.toString();
        if (s.equals(lastEffectsSig)) return;
        lastEffectsSig = s;
        JsonObject o = ev("effects");
        JsonArray arr = new JsonArray();
        for (MobEffectInstance e : p.getActiveEffects()) {
            JsonObject x = new JsonObject();
            x.addProperty("id", e.getEffect().getRegisteredName());
            x.addProperty("amp", e.getAmplifier());
            x.addProperty("dur", e.getDuration());
            arr.add(x);
        }
        o.add("list", arr);
        emit(o);
    }

    private static void env(Minecraft mc, LocalPlayer p) {
        Level level = mc.level;
        BlockPos bp = p.blockPosition();
        String dim = level.dimension().identifier().toString();
        String biome = level.getBiome(bp).getRegisteredName();
        long time = level.getOverworldClockTime() % 24000L;
        String weather = level.isThundering() ? "thunder" : level.isRaining() ? "rain" : "clear";
        int light = level.getMaxLocalRawBrightness(bp);
        String gm = mc.gameMode == null ? "?" : mc.gameMode.getPlayerMode().name();
        // time & light drift constantly; only the coarse parts gate emission
        String sig = dim + biome + weather + gm + (time / 1000) + light;
        if (sig.equals(lastEnvSig)) return;
        lastEnvSig = sig;
        JsonObject o = ev("env");
        o.addProperty("dim", dim);
        o.addProperty("biome", biome);
        o.addProperty("time", time);
        o.addProperty("weather", weather);
        o.addProperty("light", light);
        o.addProperty("mode", gm);
        emit(o);
    }

    private static void entities(LocalPlayer p, Level level) {
        AABB box = p.getBoundingBox().inflate(24);
        List<Entity> list = new ArrayList<>(level.getEntities(p, box, e -> true));
        list.sort(Comparator.comparingDouble(e -> e.distanceToSqr(p)));
        if (list.size() > 32) list = list.subList(0, 32);
        JsonObject o = ev("ents");
        JsonArray arr = new JsonArray();
        for (Entity e : list) {
            JsonObject x = new JsonObject();
            x.addProperty("id", e.getId());
            x.addProperty("type", EntityType.getKey(e.getType()).toString());
            x.add("pos", J.vec(e.position(), 2));
            x.addProperty("yaw", J.r(e.getYRot(), 1));
            if (e instanceof LivingEntity le) x.addProperty("hp", J.r(le.getHealth(), 1));
            if (e instanceof Enemy) x.addProperty("hostile", true);
            arr.add(x);
        }
        o.add("list", arr);
        emit(o);
    }

    /**
     * 9x6x9 block neighbourhood around the feet (dx,dz -4..4; dy -2..3), palette-encoded, emitted
     * whenever the player's block position changes -- the terrain the movement is reacting to.
     * Order: y outer, then z, then x.
     */
    private static void grid(LocalPlayer p, Level level) {
        BlockPos c = p.blockPosition();
        if (c.equals(lastGridPos) && tickCount % 40 != 0) return;
        lastGridPos = c;
        Map<BlockState, Integer> palette = new LinkedHashMap<>();
        JsonArray cells = new JsonArray(486);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dy = -2; dy <= 3; dy++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dx = -4; dx <= 4; dx++) {
                    BlockState st = level.getBlockState(m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz));
                    Integer idx = palette.get(st);
                    if (idx == null) {
                        idx = palette.size();
                        palette.put(st, idx);
                    }
                    cells.add(idx);
                }
            }
        }
        JsonObject o = ev("grid");
        o.add("origin", J.pos(c));
        JsonArray pal = new JsonArray();
        for (BlockState st : palette.keySet()) pal.add(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
        o.add("palette", pal);
        o.add("cells", cells);
        emit(o);
    }

    // ------------------------------------------------------------------ header

    private static JsonObject header(Minecraft mc) {
        LocalPlayer p = mc.player;
        JsonObject o = new JsonObject();
        o.addProperty("type", "header");
        o.addProperty("schema", SCHEMA);
        o.addProperty("mod", FabricLoader.getInstance().getModContainer("mimic").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?"));
        o.addProperty("mc", "26.3");
        o.addProperty("startedAt", java.time.Instant.ofEpochMilli(startWallMs).toString());

        JsonObject t = new JsonObject();
        t.addProperty("id", task.id);
        t.addProperty("cat", task.cat);
        t.addProperty("title", task.title);
        t.addProperty("desc", task.desc);
        t.addProperty("cmd", task.cmd);
        t.addProperty("diff", task.diff);
        o.add("task", t);

        o.addProperty("player", p.getGameProfile().name());
        o.addProperty("world", mc.hasSingleplayerServer() ? "singleplayer"
                : mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "unknown");

        JsonObject opt = new JsonObject();
        opt.addProperty("sensitivity", mc.options.sensitivity().get());
        opt.addProperty("fov", mc.options.fov().get());
        opt.addProperty("guiScale", mc.getWindow().getGuiScale());
        opt.addProperty("invertX", mc.options.invertMouseX().get());
        opt.addProperty("invertY", mc.options.invertMouseY().get());
        opt.addProperty("autoJump", mc.options.autoJump().get());
        opt.addProperty("toggleCrouch", mc.options.toggleCrouch().get());
        opt.addProperty("toggleSprint", mc.options.toggleSprint().get());
        opt.addProperty("camera", mc.options.getCameraType().name());
        opt.addProperty("windowW", mc.getWindow().getWidth());
        opt.addProperty("windowH", mc.getWindow().getHeight());
        o.add("options", opt);

        JsonObject binds = new JsonObject();
        for (KeyMapping km : mc.options.keyMappings) binds.addProperty(km.getName(), km.saveString());
        o.add("keybinds", binds);

        JsonArray chat = new JsonArray();
        for (JsonObject c : CHAT_HISTORY) chat.add(c);
        o.add("chatHistory", chat);

        JsonObject sizes = new JsonObject();
        sizes.addProperty("gridDx", "-4..4");
        sizes.addProperty("gridDy", "-2..3");
        sizes.addProperty("gridDz", "-4..4");
        sizes.addProperty("inBits", "1 fwd,2 back,4 left,8 right,16 jump,32 sneak,64 sprint,128 attack,256 use");
        sizes.addProperty("stBits", "1 sprinting,2 sneaking,4 swimming,8 inWater,16 flying,32 onFire,64 usingItem,128 blocking,256 riding,512 paused");
        o.add("legend", sizes);
        return o;
    }

    // keep for tooling that wants episode counts without parsing
    public static Map<String, Integer> countEpisodesByOutcome() {
        Map<String, Integer> out = new HashMap<>();
        Path dir = dataDir().resolve("episodes");
        if (!Files.isDirectory(dir)) return out;
        try (var s = Files.list(dir)) {
            s.forEach(f -> {
                String n = f.getFileName().toString();
                for (String k : new String[]{"success", "fail", "abort", "interrupted"}) {
                    if (n.endsWith("_" + k + ".jsonl.gz")) out.merge(k, 1, Integer::sum);
                }
            });
        } catch (IOException ignored) {
        }
        return out;
    }
}
