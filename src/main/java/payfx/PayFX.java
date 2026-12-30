package payfx;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import java.util.*;
import java.util.regex.*;

public class PayFX implements ClientModInitializer {
    static final float VOLUME = 0.35f; // 0.0 to 1.0

    // Anchored to the whole line, so chat messages pretending to be payments are ignored
    static final Pattern PAID = Pattern.compile("^(\\.?\\w+) paid you \\$ ?([\\d,.]+[KMBT]?)\\.?$", Pattern.CASE_INSENSITIVE);

    record Pay(String name, double amount, int tier) {}
    final Deque<Pay> queue = new ArrayDeque<>();
    Pay now;
    record Card(String name, String amount, long time) {}
    final List<Card> cards = new ArrayList<>(); // newest first
    long start;
    int stage;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            Matcher m = PAID.matcher(msg.getString().replaceAll("§.", "").trim());
            if (m.matches()) add(m.group(1), m.group(2));
        });
        ClientCommandRegistrationCallback.EVENT.register((d, access) -> d.register(
            ClientCommands.literal("paytest").then(
                ClientCommands.argument("amount", StringArgumentType.word()).executes(c -> {
                    add(Minecraft.getInstance().getUser().getName(), StringArgumentType.getString(c, "amount"));
                    return 1;
                }))));
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("payfx", "hud"), (ctx, delta) -> { draw(ctx); drawCards(ctx); });
    }

    static double parse(String s) {
        s = s.replace(",", "").toUpperCase(Locale.ROOT);
        int i = "KMBT".indexOf(s.charAt(s.length() - 1));
        if (i >= 0) s = s.substring(0, s.length() - 1);
        try { return Double.parseDouble(s) * Math.pow(1000, i + 1); }
        catch (NumberFormatException e) { return 0; }
    }

    void add(String name, String text) {
        double a = parse(text);
        if (a < 1e6) return;
        double[] mins = {1e7, 5e7, 1e8, 5e8, 1e9, 2.5e9, 5e9, 1e10, 2.5e10, 5e10, 7.5e10, 1e11};
        int tier = 0;
        for (double min : mins) if (a >= min) tier++;
        cards.add(0, new Card(name, "+$" + money(a), System.currentTimeMillis()));
        if (cards.size() > 6) cards.remove(6);
        if (tier == 0) sound(SoundEvents.PLAYER_LEVELUP, 1f);
        else queue.add(new Pay(name, a, tier));
    }

    static void sound(SoundEvent s, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(s, pitch, VOLUME));
    }

    void draw(GuiGraphicsExtractor ctx) {
        long time = System.currentTimeMillis();
        if (now == null) {
            now = queue.poll();
            if (now == null) return;
            start = time;
            stage = 0;
        }
        float t = (time - start) / 1000f;
        int tier = now.tier;
        float length = 3.5f + tier * 0.55f;
        if (t > length) { now = null; return; }
        int w = ctx.guiWidth(), h = ctx.guiHeight(), cx = w / 2, cy = h / 2;
        float boom = tier == 2 ? 1.5f : 0;

        if (stage == 0) {
            stage = 1;
            sound(tier >= 3 && tier <= 7 ? SoundEvents.BEACON_ACTIVATE : SoundEvents.FIREWORK_ROCKET_LAUNCH, 1f);
        }
        if (stage == 1 && t >= boom) {
            stage = 2;
            sound(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 1f);
            sound(SoundEvents.FIREWORK_ROCKET_TWINKLE, 1f);
            if (tier >= 8) sound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f);
            if (tier == 12) sound(SoundEvents.ENDER_DRAGON_GROWL, 0.8f);
        }

        int alpha = (int) (255 * Math.min(1, (length - t) / 0.8f));
        if (alpha < 8) return;
        int a24 = alpha << 24;
        Random r = new Random(start);
        if (tier >= 3) ctx.fill(0, 0, w, h, (alpha / 3) << 24 | 0x0A0020);

        switch (tier) {
            case 1 -> burst(ctx, r, cx, cy, t, a24, 0xFFDD55);
            case 2 -> { // 50m rocket
                if (t < boom) {
                    int y = (int) (h - (h - cy) * (t / boom) * (t / boom));
                    ctx.fill(cx - 4, y, cx + 4, y + 18, 0xFFEEEEEE);
                    ctx.fill(cx - 2, y - 6, cx + 2, y, 0xFFFF3333);
                    for (int i = 0; i < 40; i++)
                        dot(ctx, cx + r.nextInt(11) - 5, y + 18 + (int) ((r.nextInt(60) + t * 120) % 60), 3, i % 2 == 0 ? 0xFFFFAA00 : 0xFFFF5500);
                    return;
                }
                burst(ctx, r, cx, cy, t - boom, a24, 0xFF5555);
            }
            case 3 -> spiral(ctx, r, cx, cy, h, t, a24, false); // 100m galaxy
            case 4 -> { // 500m meteor shower
                for (int i = 0; i < 45; i++) {
                    int x = r.nextInt(w * 2), y = (int) ((r.nextInt(h) + t * (150 + r.nextInt(200))) % h);
                    for (int j = 0; j < 14; j++)
                        dot(ctx, x - y / 2 - j * 2, y - j * 4, j < 3 ? 4 : 2, a24 | (j < 3 ? 0xFFFFAA : 0xFF6600));
                }
            }
            case 5 -> spiral(ctx, r, cx, cy, h, t, a24, true); // 1b black hole
            case 6 -> { // 2.5b tornado
                for (int i = 0; i < 600; i++) {
                    float up = r.nextFloat();
                    double ang = r.nextDouble() * 7 + t * (9 - up * 5);
                    int x = cx + (int) (Math.cos(ang) * (8 + up * w * 0.3) + Math.sin(t * 2 + up * 4) * 30);
                    dot(ctx, x, (int) (h - up * h + Math.sin(ang) * 8), 3, a24 | (i % 3 == 0 ? 0xFFFFFF : 0x77DDCC));
                }
            }
            case 7 -> { // 5b lightning storm
                Random z = new Random(start + (long) (t * 8));
                for (int b = 0; b < 4; b++) {
                    int x = z.nextInt(w);
                    for (int y = 0; y < h; y += 8) {
                        int nx = x + z.nextInt(31) - 15;
                        for (int k = 0; k < 8; k++) dot(ctx, x + (nx - x) * k / 8, y + k, 3, a24 | 0xAADDFF);
                        x = nx;
                    }
                }
                if ((int) (t * 8) % 5 == 0) ctx.fill(0, 0, w, h, 0x30AACCFF);
            }
            case 8 -> { // 10b supernova
                for (int b = 0; b < 8; b++)
                    burst(ctx, r, b == 0 ? cx : r.nextInt(w), b == 0 ? cy : r.nextInt(h), t - b * 0.35f, a24, rainbow(b / 8f));
            }
            case 9 -> { // 25b money rain
                var font = Minecraft.getInstance().font;
                for (int i = 0; i < 160; i++) {
                    int x = r.nextInt(w), y = (int) ((r.nextInt(h) + t * (60 + r.nextInt(120))) % h);
                    ctx.text(font, "$", x + (int) (Math.sin(t * 3 + i) * 8), y, a24 | (i % 4 == 0 ? 0xFFD700 : 0x55FF55), true);
                }
                for (int b = 0; b < 6; b++) burst(ctx, r, r.nextInt(w), r.nextInt(cy), t - b * 0.7f, a24, 0x55FF55);
            }
            case 10 -> { // 50b rainbow portal
                for (int ring = 0; ring < 14; ring++) {
                    double rad = ((ring / 14.0 + t * 0.35) % 1) * w * 0.65;
                    int color = a24 | rainbow(ring / 14f + t * 0.3f);
                    for (int i = 0; i < 90; i++) {
                        double ang = i * Math.PI / 45 + t * (ring % 2 == 0 ? 1 : -1);
                        dot(ctx, cx + (int) (Math.cos(ang) * rad), cy + (int) (Math.sin(ang) * rad * 0.65), 4, color);
                    }
                }
            }
            case 11 -> { // 75b exploding sun
                for (int i = 0; i < 24; i++) {
                    double ang = i * Math.PI / 12 + t * 0.5;
                    for (int d = 40; d < w * 0.7; d += 6)
                        dot(ctx, cx + (int) (Math.cos(ang) * d), cy + (int) (Math.sin(ang) * d), 3 + d / 40, (alpha / 2) << 24 | 0xFFAA22);
                }
                int rad = (int) (35 + Math.sin(t * 8) * 6);
                for (int y = -rad; y <= rad; y++) {
                    int half = (int) Math.sqrt(rad * rad - y * y);
                    ctx.fill(cx - half, cy + y, cx + half, cy + y + 1, a24 | 0xFFEE88);
                }
                for (int b = 0; b < 8; b++) burst(ctx, r, r.nextInt(w), r.nextInt(h), t - 1 - b * 0.5f, a24, 0xFF7722);
            }
            case 12 -> { // 100b big bang: everything
                spiral(ctx, r, cx, cy, h, t, a24, false);
                for (int b = 0; b < 16; b++)
                    burst(ctx, r, b == 0 ? cx : r.nextInt(w), b == 0 ? cy : r.nextInt(h), t - b * 0.35f, a24, rainbow(b / 16f));
                if (t < 0.8f) ctx.fill(0, 0, w, h, (int) (180 * (1 - t / 0.8f)) << 24 | 0xFFFFFF);
            }
            default -> {}
        }

        String[] titles = {"", "NICE!", "ROCKET MONEY", "GALAXY", "METEOR SHOWER", "BLACK HOLE", "TORNADO",
            "THUNDER MONEY", "SUPERNOVA", "MONEY RAIN", "PORTAL", "EXPLODING SUN", "BIG BANG"};
        var font = Minecraft.getInstance().font;
        ctx.pose().pushMatrix();
        ctx.pose().translate(cx, h * 0.25f);
        float s = 2 + tier * 0.14f;
        ctx.pose().scale(s, s);
        ctx.centeredText(font, titles[tier], 0, -12, a24 | 0xFFD700);
        ctx.centeredText(font, now.name + " paid you $" + money(now.amount), 0, 2, a24 | 0x55FF55);
        ctx.pose().popMatrix();
    }

    static void dot(GuiGraphicsExtractor ctx, int x, int y, int size, int argb) {
        ctx.fill(x, y, x + size, y + size, argb);
    }

    static int rainbow(float hue) {
        return java.awt.Color.HSBtoRGB(hue, 0.8f, 1f) & 0xFFFFFF;
    }

    static void burst(GuiGraphicsExtractor ctx, Random r, int bx, int by, float age, int a24, int color) {
        for (int i = 0; i < 100; i++) {
            double ang = r.nextDouble() * Math.PI * 2, speed = 30 + r.nextDouble() * 130;
            if (age < 0 || age > 2) continue;
            double dist = speed * (1 - Math.exp(-2 * age));
            int alpha = Math.max(8, (int) ((a24 >>> 24) * (1 - age / 2)));
            dot(ctx, bx + (int) (Math.cos(ang) * dist), by + (int) (Math.sin(ang) * dist + 30 * age * age), 3, alpha << 24 | color);
        }
    }

    static void spiral(GuiGraphicsExtractor ctx, Random r, int cx, int cy, int h, float t, int a24, boolean hole) {
        for (int i = 0; i < 500; i++) {
            double d = r.nextDouble();
            double ang = i % 4 * Math.PI / 2 + d * 5 + t * (hole ? 3 : 1) + r.nextDouble() * 0.5;
            double rad = hole ? 30 + ((d - t * 0.3) % 1 + 1) % 1 * h * 0.55 : d * h * 0.55;
            int color = hole ? 0xFF8800 : i % 3 == 0 ? 0x66CCFF : i % 3 == 1 ? 0xCC66FF : 0xFFFFFF;
            dot(ctx, cx + (int) (Math.cos(ang) * rad * 1.5), cy + (int) (Math.sin(ang) * rad * 0.7), 2, a24 | color);
        }
    }

    static String money(double a) {
        return a >= 1e9 ? fmt(a / 1e9) + "B" : fmt(a / 1e6) + "M";
    }

    void drawCards(GuiGraphicsExtractor ctx) {
        long time = System.currentTimeMillis();
        cards.removeIf(c -> time - c.time() > 6000);
        var mc = Minecraft.getInstance();
        var font = mc.font;
        for (int i = 0; i < cards.size(); i++) {
            Card c = cards.get(i);
            int width = Math.max(font.width(c.name()), font.width(c.amount())) + 36;
            float slide = Math.max(0, 1 - (time - c.time()) / 200f); // slides in from the right
            int x = ctx.guiWidth() - width - 4 - (i % 2 == 0 ? 0 : 8) + (int) (slide * (width + 16));
            int y = 30 + i * 30;
            ctx.fill(x, y, x + width, y + 28, 0xCC111111);
            ctx.fill(x, y, x + 2, y + 28, 0xFF55FF55);
            var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(c.name());
            PlayerSkin skin = info != null ? info.getSkin()
                : DefaultPlayerSkin.get(UUID.nameUUIDFromBytes(c.name().getBytes()));
            PlayerFaceExtractor.extractRenderState(ctx, skin, x + 6, y + 4, 20);
            ctx.text(font, c.name(), x + 31, y + 5, 0xFFFFFFFF, true);
            ctx.text(font, c.amount(), x + 31, y + 16, 0xFF55FF55, true);
        }
    }

    static String fmt(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }
}
