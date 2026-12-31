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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
    int lastDing;
    int reels; // whether the chest has landed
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
            lastDing = -1;
            reels = 0;
        }
        float t = (time - start) / 1000f;
        int tier = now.tier;
        float length = tier == 12 ? 14 : tier == 4 ? 7 : 3.5f + tier * 0.45f;
        if (t > length) { now = null; return; }
        int w = ctx.guiWidth(), h = ctx.guiHeight(), cx = w / 2, cy = h / 2;
        float boom = tier == 2 ? 1.5f : tier == 4 ? 2.2f : tier == 5 || tier == 12 ? 2.5f : 0;

        if (stage == 0) {
            stage = 1;
            sound(tier >= 3 && tier <= 7 && tier != 5 && tier != 4 ? SoundEvents.BEACON_ACTIVATE : SoundEvents.FIREWORK_ROCKET_LAUNCH, 1f);
        }
        if (tier == 4 && reels == 0 && t >= 0.8f) { // the thud when the chest lands
            reels = 1;
            sound(SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, 0.5f);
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
        // sky tint per tier: space, gold, red, green storm, night, void, matrix, deep blue, orange
        int[] sky = {0, 0, 0, 0x0A0030, 0x3A2500, 0x220000, 0x0F3328, 0x000814, 0x000000, 0x003311, 0x001144, 0x441500, 0x000000};
        int[] dark = {0, 0, 0, 110, 70, 80, 120, 150, 190, 90, 130, 80, 100};
        ctx.fill(0, 0, w, h, (alpha * dark[tier] / 255) << 24 | sky[tier]);

        if (tier == 2 && t < boom) { effect(ctx, r, tier, t, a24); return; }
        effect(ctx, r, tier, t, a24);

        items(ctx, r, tier, t);
        if (t >= boom && (tier == 1 || tier == 12)) hype(ctx, now.amount, t, a24);
        float count = Math.max(0, Math.min(1, (t - boom) / 1.5f));
        double shown = count >= 1 ? now.amount : Math.floor(now.amount * count / 1e6) * 1e6;
        int ding = (int) (count * 12);
        if (t >= boom && ding != lastDing) {
            lastDing = ding;
            sound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.7f + ding * 0.1f);
        }

        String[] titles = {"", "NICE!", "ROCKET MONEY", "GALAXY", "MEGA LOOT", "NUKED", "TORNADO",
            "THUNDER MONEY", "BLACK HOLE", "MONEY RAIN", "PORTAL", "EXPLODING SUN", "BIG BANG"};
        var font = Minecraft.getInstance().font;
        ctx.pose().pushMatrix();
        float shake = Math.max(0, 1 - Math.abs(t - boom) * 1.5f) * (2 + tier);
        ctx.pose().translate(cx + (float) Math.sin(t * 90) * shake, h * new float[] {0, 0.25f, 0.25f, 0.82f, 0.14f, 0.3f, 0.12f, 0.5f, 0.85f, 0.5f, 0.5f, 0.15f, 0.22f}[tier] + (float) Math.cos(t * 70) * shake);
        float s = (2 + tier * 0.14f) * (1 + (float) Math.sin(t * 6) * 0.05f);
        // now.name is whoever actually paid you
        String rest = tier == 3 ? " paid $" + money(shown) + " and created a new universe"
            : tier == 4 ? " paid you $" + money(shown) + " and dropped a treasure vault"
            : tier == 5 || tier == 12 ? " dropped a $" + money(shown) + " nuke on you"
            : " paid you $" + money(shown);
        String full = tier == 3 ? " paid $" + money(now.amount) + " and created a new universe"
            : tier == 4 ? " paid you $" + money(now.amount) + " and dropped a treasure vault"
            : tier == 5 || tier == 12 ? " dropped a $" + money(now.amount) + " nuke on you"
            : " paid you $" + money(now.amount);
        String longest = now.name + full;
        s = Math.min(s, (w - 20f) / Math.max(1, font.width(longest)));
        ctx.pose().scale(s, s);
        boolean warning = (tier == 5 || tier == 12) && t < boom;
        ctx.centeredText(font, warning ? "\u26A0 NUKE INCOMING \u26A0" : titles[tier], 0, -12, a24 | (warning ? 0xFF3333 : 0xFFD700));
        int left = -(font.width(now.name) + font.width(rest)) / 2;
        name(ctx, now.name, left, 2, a24, now.amount);
        ctx.text(font, rest, left + font.width(now.name), 2, a24 | 0x55FF55, true);
        ctx.pose().popMatrix();
    }

    void effect(GuiGraphicsExtractor ctx, Random r, int tier, float t, int a24) {
        int w = ctx.guiWidth(), h = ctx.guiHeight(), cx = w / 2, cy = h / 2, alpha = a24 >>> 24;
        float boom = tier == 2 ? 1.5f : 0;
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
            case 3 -> blackHole(ctx, r, cx, cy, h * 0.13f, t, a24); // 100m galaxy
            case 4 -> chest(ctx, t, a24); // 500m loot vault
            case 5 -> { // 1b nuke
                if (t < 2.5f) {
                    ctx.fill(0, 0, w, h, (int) (60 + 50 * Math.abs(Math.sin(t * 6))) << 24 | 0xAA0000);
                    nuke(ctx, cx, (int) (-60 + (h * 0.75f + 60) * (t / 2.5f) * (t / 2.5f)), t);
                } else if (t < 3.5f) ctx.fill(0, 0, w, h, (int) (255 * (3.5f - t)) << 24 | 0xFFFFFF);
            }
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
            case 8 -> { // 10b black hole supernova
                blackHole(ctx, r, cx, cy, h * 0.19f, t, a24);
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
            case 10 -> { // 50b hyperspace portal
                // warp streaks flying out of the middle
                for (int i = 0; i < 140; i++) {
                    double ang = r.nextDouble() * Math.PI * 2, offset = r.nextDouble();
                    double p = (offset + t * 0.9) % 1;
                    int color = a24 | rainbow(i / 140f + t * 0.2f);
                    for (int j = 0; j < 7; j++) {
                        double rad = 30 + p * p * w * 0.75 - j * p * 9;
                        dot(ctx, cx + (int) (Math.cos(ang) * rad), cy + (int) (Math.sin(ang) * rad), j < 2 ? 3 : 2, color);
                    }
                }
                // twisting rainbow arms
                for (int arm = 0; arm < 6; arm++) {
                    for (int i = 0; i < 45; i++) {
                        double ang = arm * Math.PI / 3 + i * 0.12 - t * 3;
                        double rad = 25 + i * h * 0.012;
                        dot(ctx, cx + (int) (Math.cos(ang) * rad * 1.4), cy + (int) (Math.sin(ang) * rad), 4, a24 | rainbow(arm / 6f + i / 90f - t));
                    }
                }
                orb(ctx, cx, cy, (int) (18 + Math.sin(t * 10) * 5), a24 | rainbow(t * 0.7f));
                // a shockwave every half second, plus fireworks
                for (int k = 0; k < 3; k++) {
                    float age = (t + k * 0.5f) % 1.5f;
                    ring(ctx, cx, cy, age * w * 0.5f, (int) (alpha * (1 - age / 1.5f)) << 24 | rainbow(k / 3f));
                }
                for (int b = 0; b < 10; b++)
                    burst(ctx, r, r.nextInt(w), r.nextInt(h), t - 0.5f - b * 0.6f, a24, rainbow(b / 10f));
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
            case 12 -> { // 100b: charge up, detonate, then everything at once
                if (t < 2.5f) { // red warning sky while the nuke falls
                    ctx.fill(0, 0, w, h, (int) (60 + 50 * Math.abs(Math.sin(t * 6))) << 24 | 0xAA0000);
                    nuke(ctx, cx, (int) (-60 + (h * 0.75f + 60) * (t / 2.5f) * (t / 2.5f)), t);
                } else {
                    float e = t - 2.5f;
                    effect(ctx, r, 10, e, a24);
                    effect(ctx, r, 3, e, a24);
                    effect(ctx, r, 9, e, a24);
                    effect(ctx, r, 7, e, a24);
                    for (int b = 0; b < 20; b++)
                        burst(ctx, r, b < 3 ? cx : r.nextInt(w), b < 3 ? cy : r.nextInt(h), e - b * 0.3f, a24, rainbow(b / 20f));
                    for (int k = 0; k < 5; k++) ring(ctx, cx, cy, (e - k * 0.25f) * w * 0.7f, a24 | rainbow(k / 5f));
                    if (e < 1) ctx.fill(0, 0, w, h, (int) (255 * (1 - e)) << 24 | 0xFFFFFF);
                }
            }
            default -> {}
        }
    }

    // Real Minecraft item and block icons, a different set for every tier
    void items(GuiGraphicsExtractor ctx, Random r, int tier, float t) {
        int w = ctx.guiWidth(), h = ctx.guiHeight(), cx = w / 2, cy = h / 2;
        switch (tier) {
            case 1 -> fountain(ctx, r, t, 25, Items.EMERALD);
            case 2 -> {
                if (t < 1.5f) icon(ctx, Items.FIREWORK_ROCKET, cx, h - (h - cy) * (t / 1.5f) * (t / 1.5f), 4);
                else fountain(ctx, r, t - 1.5f, 40, Items.GOLD_INGOT, Items.EMERALD);
            }
            case 4 -> {
                if (t > 2.2f) fountain(ctx, r, t - 2.2f, 90, Items.GOLD_INGOT, Items.EMERALD, Items.DIAMOND, Items.NETHER_STAR);
            }
            case 5 -> {
                if (t > 2.5f) {
                    mushroom(ctx, cx, h, t - 2.5f);
                    fountain(ctx, r, t - 2.5f, 40, Items.TNT, Items.GRASS_BLOCK);
                }
            }
            case 6 -> orbit(ctx, r, t * 4, 55, 1, Items.GRASS_BLOCK, Items.DIRT, Items.OAK_LOG);
            case 7 -> rain(ctx, r, t, 25, 350, Items.TRIDENT);
            case 9 -> rain(ctx, r, t, 90, 90, Items.EMERALD, Items.GOLD_INGOT, Items.DIAMOND, Items.EMERALD_BLOCK);
            case 11 -> fountain(ctx, r, t - 1, 70, Items.GOLD_BLOCK, Items.BLAZE_POWDER);
            case 12 -> {
                if (t > 2.5f) fountain(ctx, r, t - 2.5f, 80, Items.TNT, Items.DIAMOND_BLOCK, Items.EMERALD_BLOCK, Items.GOLD_BLOCK);
                if (t > 2.8f) rain(ctx, r, t, 60, 100, Items.NETHER_STAR, Items.EMERALD);
                if (t > 2.5f) mushroom(ctx, cx, h, t - 2.5f);
            }
            default -> {}
        }
    }

    static void icon(GuiGraphicsExtractor ctx, Item item, float x, float y, float scale) {
        ctx.pose().pushMatrix();
        ctx.pose().translate(x, y);
        ctx.pose().scale(scale, scale);
        ctx.item(new ItemStack(item), -8, -8);
        ctx.pose().popMatrix();
    }

    static void rain(GuiGraphicsExtractor ctx, Random r, float t, int count, int speed, Item... set) {
        int w = ctx.guiWidth(), h = ctx.guiHeight();
        for (int i = 0; i < count; i++) {
            int x = r.nextInt(w);
            float y = (r.nextInt(h) + t * (speed + r.nextInt(speed))) % (h + 30) - 15;
            icon(ctx, set[i % set.length], x, y, 1 + r.nextFloat());
        }
    }

    // blasts out of the middle and falls with gravity
    static void fountain(GuiGraphicsExtractor ctx, Random r, float t, int count, Item... set) {
        int cx = ctx.guiWidth() / 2, cy = ctx.guiHeight() / 2;
        for (int i = 0; i < count; i++) {
            float vx = r.nextInt(401) - 200, vy = -60 - r.nextInt(200), delay = r.nextFloat(), age = t - delay;
            if (age > 0) icon(ctx, set[i % set.length], cx + vx * age, cy + vy * age + 110 * age * age, 1.5f);
        }
    }

    static void orbit(GuiGraphicsExtractor ctx, Random r, float t, int count, int dir, Item... set) {
        int cx = ctx.guiWidth() / 2, cy = ctx.guiHeight() / 2, h = ctx.guiHeight();
        for (int i = 0; i < count; i++) {
            double start = r.nextDouble(), ang = r.nextDouble() * Math.PI * 2 + t * 1.5;
            // dir -1 pulls things into the middle
            double far = dir < 0 ? ((start - t * 0.25) % 1 + 1) % 1 : 0.2 + start * 0.8;
            double rad = far * h * 0.65;
            icon(ctx, set[i % set.length], cx + (float) (Math.cos(ang * dir) * rad * 1.4), cy + (float) (Math.sin(ang * dir) * rad * 0.7), (float) (0.6 + far * 1.4));
        }
    }

    static void nuke(GuiGraphicsExtractor ctx, int cx, int y, float t) {
        String[] art = {"gg...gg", "ggg.ggg", ".ggggg.", "..ggg..", ".ggggg.", "ggggggg", "yyyyyyy",
            "ggkykgg", "gggkggg", "ggkykgg", "ggggggg", ".ggggg.", "..ggg.."};
        int px = 6;
        for (int row = 0; row < art.length; row++)
            for (int col = 0; col < 7; col++) {
                char c = art[row].charAt(col);
                if (c == '.') continue;
                int color = c == 'y' ? 0xFFFFCC00 : c == 'k' ? 0xFF111111 : col < 2 ? 0xFF7A8F4A : col > 4 ? 0xFF3C4A24 : 0xFF566B32;
                ctx.fill(cx - 21 + col * px, y + row * px, cx - 21 + (col + 1) * px, y + (row + 1) * px, color);
            }
        Random z = new Random((long) (t * 30));
        for (int i = 1; i < 14; i++) {
            int x = cx - 5 + z.nextInt(7) - 3;
            ctx.fill(x, y - i * 9, x + 10, y - i * 9 + 8, (200 - i * 13) << 24 | 0xCCCCCC);
        }
    }

    // blocky mushroom cloud that rises from the bottom of the screen
    static void mushroom(GuiGraphicsExtractor ctx, int cx, int h, float t) {
        float grow = Math.min(1, t / 2.5f), fade = Math.max(0, Math.min(1, (9 - t) / 2));
        if (fade <= 0) return;
        Random r = new Random(7);
        int top = (int) (h - h * 0.6f * grow);
        for (int i = 0; i < 520; i++) {
            boolean cap = i < 330;
            double ang = r.nextDouble() * Math.PI * 2, d = Math.sqrt(r.nextDouble());
            int x = cx + (int) (Math.cos(ang) * d * (cap ? 30 + 110 * grow : 22));
            int y = cap ? top + (int) (Math.sin(ang) * d * (15 + 40 * grow)) : top + (int) (r.nextDouble() * (h - top));
            int[] colors = {0xFFEE66, 0xFF9922, 0xDD4411, 0x665550, 0x443B38};
            int color = colors[Math.min(4, (int) (d * 3 + r.nextInt(2) + (t > 3 ? 1 : 0)))];
            ctx.fill(x / 8 * 8, y / 8 * 8, x / 8 * 8 + 8, y / 8 * 8 + 8, (int) (235 * fade) << 24 | color);
        }
    }

    // 100m and up: every letter is a moving rainbow with a soft glow behind it
    // gold 100m, ice 500m, fire 1b, pink/purple 10b, rainbow 100b
    static int nameColor(double amount, float wave) {
        if (amount >= 1e11) return rainbow(wave);
        float w = (float) Math.abs(Math.sin(wave * Math.PI * 2));
        if (amount >= 1e10) return mix(0xAA33FF, 0xFF66CC, w);
        if (amount >= 1e9) return mix(0xFF2200, 0xFFCC22, w);
        if (amount >= 5e8) return mix(0x22AAFF, 0xEEFFFF, w);
        return mix(0xFFAA00, 0xFFFFAA, w);
    }

    static int mix(int a, int b, float f) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int x = (a >> shift) & 255, y = (b >> shift) & 255;
            out |= (int) (x + (y - x) * f) << shift;
        }
        return out;
    }

    // pulsing screen edges plus spinning confetti
    static void hype(GuiGraphicsExtractor ctx, double amount, float t, int a24) {
        int w = ctx.guiWidth(), h = ctx.guiHeight(), alpha = a24 >>> 24;
        float pulse = 0.6f + 0.4f * (float) Math.sin(t * 8);
        int edge = amount >= 1e8 ? nameColor(amount, t * 0.5f) : 0x55FF55;
        for (int i = 0; i < 12; i++) {
            int color = (int) (alpha * pulse * (12 - i) / 40) << 24 | edge;
            int d = i * 3;
            ctx.fill(d, d, w - d, d + 3, color);
            ctx.fill(d, h - d - 3, w - d, h - d, color);
            ctx.fill(d, d + 3, d + 3, h - d - 3, color);
            ctx.fill(w - d - 3, d + 3, w - d, h - d - 3, color);
        }
        Random r = new Random(99);
        for (int i = 0; i < 90; i++) {
            int x = r.nextInt(w) + (int) (Math.sin(t * 3 + i) * 10);
            int y = (int) ((r.nextInt(h) + t * (40 + r.nextInt(80))) % h);
            int size = 1 + (int) (4 * Math.abs(Math.sin(t * 6 + i)));
            ctx.fill(x, y, x + 4, y + size, a24 | rainbow(i / 90f));
        }
    }

    static void name(GuiGraphicsExtractor ctx, String text, int x, int y, int a24, double amount) {
        var font = Minecraft.getInstance().font;
        if (amount < 1e8) {
            ctx.text(font, text, x, y, a24 | 0xFFFFFF, true);
            return;
        }
        float time = System.currentTimeMillis() % 2000 / 2000f;
        for (int i = 0; i < text.length(); i++) {
            String letter = text.substring(i, i + 1);
            int color = nameColor(amount, i * 0.08f - time);
            int glow = ((a24 >>> 24) / 4) << 24 | color;
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++) ctx.text(font, letter, x + dx, y + dy, glow, false);
            ctx.text(font, letter, x, y, a24 | color, true);
            x += font.width(letter);
        }
    }

    // smooth black hole: purple haze, halo, tilted orange disk, streaking stars
    static void blackHole(GuiGraphicsExtractor ctx, Random r, int cx, int cy, float size, float t, int a24) {
        float fade = (a24 >>> 24) / 255f;
        int q = (int) (size * 4 * Math.min(1, t)); // drawn at quarter scale so edges are smooth
        if (q < 4) return;
        ctx.pose().pushMatrix();
        ctx.pose().translate(cx, cy);
        ctx.pose().scale(0.25f, 0.25f);
        for (int i = 14; i >= 1; i--) // haze
            band(ctx, (int) (q * (1 + i * 0.22f)), (int) (q * (0.5f + i * 0.13f)), 0, (int) (16 * fade) << 24 | (i > 6 ? 0x5522BB : 0xAA3377), false);
        for (int i = 6; i >= 0; i--) // halo around the hole
            band(ctx, q + i * 3, q + i * 3, q - 2, (int) ((i == 0 ? 230 : 35) * fade) << 24 | 0xFFAA55, false);
        disk(ctx, q, fade, false);
        band(ctx, q - 2, q - 2, 0, (int) (255 * fade) << 24, false);
        disk(ctx, q, fade, true); // front of the disk passes over the hole
        for (int i = 0; i < 260; i++) {
            double far = 1.3 + r.nextDouble() * 2.6, ang = r.nextDouble() * Math.PI * 2 + t * 2.2 / far;
            int color = r.nextBoolean() ? 0xFFDDAA : 0xAA99FF;
            for (int j = 0; j < 5; j++) {
                double back = ang - j * 0.025;
                int x = (int) (Math.cos(back) * q * far), y = (int) (Math.sin(back) * q * far * 0.38);
                ctx.fill(x, y, x + 4, y + 3, (int) ((220 - j * 42) * fade) << 24 | color);
            }
        }
        ctx.pose().popMatrix();
    }

    static void disk(GuiGraphicsExtractor ctx, int q, float fade, boolean front) {
        int[] colors = {0x883322, 0xCC5522, 0xEE7722, 0xFFAA44, 0xFFDD99, 0xFFF5DD, 0x553311};
        for (int i = 0; i < colors.length; i++) {
            float wide = 2.3f - i * 0.17f;
            band(ctx, (int) (q * wide), (int) (q * wide * 0.27f), (int) (q * (wide - 0.17f)), (int) (200 * fade) << 24 | colors[i], front);
        }
    }

    // ring-shaped ellipse drawn in thin slices; innerX 0 means filled
    static void band(GuiGraphicsExtractor ctx, int rx, int ry, int innerX, int argb, boolean lowerHalfOnly) {
        if (rx <= 0 || ry <= 0) return;
        float innerY = innerX * ry / (float) rx;
        for (int y = lowerHalfOnly ? 0 : -ry; y < ry; y += 2) {
            float v = (y + 1) / (float) ry;
            int out = (int) (rx * Math.sqrt(Math.max(0, 1 - v * v)));
            float u = innerY > 0 ? (y + 1) / innerY : 2;
            if (Math.abs(u) >= 1) ctx.fill(-out, y, out, y + 2, argb);
            else {
                int in = (int) (innerX * Math.sqrt(1 - u * u));
                ctx.fill(-out, y, -in, y + 2, argb);
                ctx.fill(in, y, out, y + 2, argb);
            }
        }
    }

    // 500m: a giant chest slams down, rattles, then bursts open with a beam of light
    static void chest(GuiGraphicsExtractor ctx, float t, int a24) {
        int w = ctx.guiWidth(), h = ctx.guiHeight(), alpha = a24 >>> 24;
        int cx = w / 2, floor = (int) (h * 0.78f);
        boolean open = t >= 2.2f;
        float fall = Math.min(1, t / 0.8f);
        int y = (int) (-80 + (floor + 80) * fall * fall);
        if (t > 0.8f && !open) cx += (int) (Math.sin(t * 60) * (t - 0.8f) * 6); // rattling harder and harder
        if (open) {
            for (int i = 10; i >= 1; i--) { // golden beam and spinning light rays
                ctx.fill(cx - i * 6, 0, cx + i * 6, floor - 40, (alpha / 14) << 24 | 0xFFDD55);
            }
            for (int ray = 0; ray < 12; ray++) {
                double ang = ray * Math.PI / 6 + t;
                for (int d = 30; d < w / 2; d += 7)
                    ctx.fill(cx + (int) (Math.cos(ang) * d), floor - 40 + (int) (Math.sin(ang) * d),
                        cx + (int) (Math.cos(ang) * d) + 2 + d / 30, floor - 38 + (int) (Math.sin(ang) * d) + d / 30, (alpha / 3) << 24 | 0xFFCC33);
            }
        }
        ctx.fill(cx - 50, y - 40, cx + 50, y, a24 | 0x3A2208); // chest body
        ctx.fill(cx - 46, y - 36, cx + 46, y - 4, a24 | 0x9C6320);
        int lid = open ? y - 82 : y - 64;
        ctx.fill(cx - 50, lid, cx + 50, lid + 24, a24 | 0x3A2208);
        ctx.fill(cx - 46, lid + 4, cx + 46, lid + 20, a24 | 0xB9772A);
        ctx.fill(cx - 7, y - 46, cx + 7, y - 26, a24 | 0xD8D8D8); // latch
        if (open) ctx.fill(cx - 46, y - 48, cx + 46, y - 40, a24 | 0xFFF2A0);
        float since = t - 0.8f;
        if (since > 0 && since < 0.5f) ring(ctx, cx, floor, since * 400, (int) (200 * (1 - since * 2)) << 24 | 0xBBAA99);
    }

    static void dot(GuiGraphicsExtractor ctx, int x, int y, int size, int argb) {
        int glow = ((argb >>> 24) / 5) << 24 | (argb & 0xFFFFFF);
        ctx.fill(x - size, y - 1, x + size * 2, y + size + 1, glow);
        ctx.fill(x - 1, y - size, x + size + 1, y + size * 2, glow);
        ctx.fill(x, y, x + size, y + size, argb);
    }

    static void orb(GuiGraphicsExtractor ctx, int cx, int cy, int radius, int argb) {
        for (int layer = 3; layer >= 1; layer--) {
            int rad = radius * layer;
            int color = ((argb >>> 24) / (layer * layer)) << 24 | (argb & 0xFFFFFF);
            for (int y = -rad; y <= rad; y += 2) {
                int half = (int) Math.sqrt(rad * rad - y * y);
                ctx.fill(cx - half, cy + y, cx + half, cy + y + 2, color);
            }
        }
    }

    static void ring(GuiGraphicsExtractor ctx, int cx, int cy, float radius, int argb) {
        if (radius <= 0 || radius > 1500) return;
        for (int i = 0; i < 180; i++) {
            double ang = i * Math.PI / 90;
            dot(ctx, cx + (int) (Math.cos(ang) * radius), cy + (int) (Math.sin(ang) * radius), 4, argb);
        }
    }

    static int rainbow(float hue) {
        return java.awt.Color.HSBtoRGB(hue, 0.8f, 1f) & 0xFFFFFF;
    }

    static void burst(GuiGraphicsExtractor ctx, Random r, int bx, int by, float age, int a24, int color) {
        if (age >= 0 && age < 0.6f) {
            orb(ctx, bx, by, (int) (14 * (1 - age / 0.6f)), a24 | 0xFFFFFF);
            ring(ctx, bx, by, age * 220, (int) ((a24 >>> 24) * (1 - age / 0.6f)) << 24 | color);
        }
        for (int i = 0; i < 80; i++) {
            double ang = r.nextDouble() * Math.PI * 2, speed = 30 + r.nextDouble() * 150;
            if (age < 0 || age > 2) continue;
            for (int j = 0; j < 4; j++) {
                float old = Math.max(0, age - j * 0.05f);
                double dist = speed * (1 - Math.exp(-2 * old));
                int alpha = Math.max(8, (int) ((a24 >>> 24) * (1 - age / 2) / (j + 1)));
                int x = bx + (int) (Math.cos(ang) * dist), y = by + (int) (Math.sin(ang) * dist + 30 * old * old);
                if (j == 0) dot(ctx, x, y, 3, alpha << 24 | color);
                else ctx.fill(x, y, x + 2, y + 2, alpha << 24 | color);
            }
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
            name(ctx, c.name(), x + 31, y + 5, 0xFF000000, parse(c.amount().substring(2)));
            ctx.text(font, c.amount(), x + 31, y + 16, 0xFF55FF55, true);
        }
    }

    static String fmt(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }
}
