package id.digidaw.opening;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.logging.Level;

/**
 * Satu sesi opening untuk satu pemain. Berjalan tiap tick:
 * sinematik pembuka, lalu satu adegan per member (masuk, lalu bergaya).
 * Semua yang tampil (NPC, partikel, ledakan kembang api) hanya terlihat oleh penonton.
 */
final class Intro extends BukkitRunnable {

    private static final Color[] PALETTE = {
            Color.RED, Color.ORANGE, Color.YELLOW, Color.LIME, Color.AQUA, Color.FUCHSIA, Color.WHITE};

    private static final Color SPOT = Color.fromRGB(255, 240, 170);

    /** Item di tangan: pedang, beliung, kapak, dan perisai di tangan kiri. */
    private static final Material[] MAIN = {
            Material.DIAMOND_SWORD, Material.DIAMOND_PICKAXE, Material.IRON_AXE,
            Material.IRON_SWORD, Material.DIAMOND_PICKAXE, Material.DIAMOND_AXE};
    private static final boolean[] SHIELD = {true, false, true, false, true, false};

    /** Satu ledakan kembang api: titik-titik warna yang mengembang lalu jatuh pelan. */
    private static final class Burst {
        final double x, y, z, reach;
        final double[][] dirs;
        final Color[] cols;
        int age = 0;
        static final int LIFE = 24;

        Burst(double x, double y, double z, double[][] dirs, Color[] cols, double reach) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.dirs = dirs;
            this.cols = cols;
            this.reach = reach;
        }
    }

    private final OpeningPlugin plugin;
    private final Player viewer;
    private final Location stage;
    private final World world;
    private final List<Member> list;

    private final int jalan, jatuh, pose, buka, total, finaleTicks, crowdMax;
    private final double jarak, tinggi, camZ, crowdDist;
    private final String serverName;
    private final Random rnd = new Random();
    private final List<Burst> bursts = new ArrayList<>();

    private int t = 0;
    private int cur = -1;
    private int sd = 1;
    private int emote = 0;
    private boolean drop = false;
    private boolean done = false;
    private Mannequin npc;
    private final List<Crowd> crowd = new ArrayList<>();
    private final List<double[]> confetti = new ArrayList<>();

    Intro(OpeningPlugin plugin, Player viewer, Location stage, List<Member> list) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.stage = stage;
        this.world = stage.getWorld();
        this.list = list;
        FileConfiguration c = plugin.getConfig();
        this.jalan = c.getInt("tick-jalan", 56);
        this.jatuh = c.getInt("tick-jatuh", 32);
        this.pose = c.getInt("tick-pose", 76);
        this.buka = c.getInt("tick-pembuka", 100);
        this.jarak = c.getDouble("jarak-jalan", 7);
        this.tinggi = c.getDouble("tinggi-jatuh", 16);
        this.camZ = c.getDouble("jarak-kamera", 6.8);
        this.serverName = c.getString("nama-server", "Digidaw Series");
        this.total = list.size();
        this.finaleTicks = c.getInt("tick-finale", 220);
        this.crowdMax = c.getInt("maks-kerumunan", 48);
        this.crowdDist = c.getDouble("jarak-kerumunan", 9);
    }

    void start() {
        plugin.saveRestore(viewer);
        viewer.setGameMode(GameMode.SPECTATOR);
        plugin.sessions.put(viewer.getUniqueId(), this);
        runTaskTimer(plugin, 0L, 1L);
    }

    /** Akhiri sesi. stopped=true bila dihentikan sebelum selesai. */
    void finish(boolean stopped) {
        if (done) return;
        done = true;
        try {
            cancel();
        } catch (IllegalStateException ignored) {
            // belum dijadwalkan
        }
        removeNpc();
        removeCrowd();
        plugin.sessions.remove(viewer.getUniqueId());
        if (viewer.isOnline()) {
            viewer.removePotionEffect(PotionEffectType.BLINDNESS);
            viewer.clearTitle();
            plugin.restore(viewer);
            if (stopped) {
                viewer.sendMessage(Component.text("The intro was stopped.", NamedTextColor.GRAY));
            } else {
                viewer.sendMessage(Component.text("Intro selesai. Selamat bermain di " + serverName + "!",
                        NamedTextColor.YELLOW));
            }
        }
    }

    @Override
    public void run() {
        try {
            step();
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING, "Kesalahan saat memutar intro", ex);
            finish(true);
        }
    }

    // ------------------------------------------------------------ alur

    private void step() {
        if (!viewer.isOnline()) {
            finish(true);
            return;
        }
        tickBursts();
        if (t < buka) {
            opening();
            t++;
            return;
        }
        int rel = t - buka;
        int seg = jalan + pose;
        int segs = list.size() * seg;
        if (rel >= segs) {
            int ft = rel - segs;
            if (ft >= finaleTicks) {
                finish(false);
                return;
            }
            finale(ft);
            if (t % 4 == 0) ambient();
            t++;
            return;
        }
        int k = rel / seg;
        int lt = rel % seg;
        if (k != cur) setup(k);
        if (lt < jalan) entry(lt);
        else pose(lt - jalan);
        if (t % 4 == 0) ambient();
        t++;
    }

    /** Sinematik pembuka: kamera terbang dari atas lalu turun ke panggung. */
    private void opening() {
        double f = buka <= 0 ? 1 : (double) t / buka;
        double g = ease(f);
        if (t == 0) blind(20);
        if (t == 8) {
            long stay = Math.max(20, buka - 40) * 50L;
            viewer.showTitle(Title.title(
                    Component.text(serverName, NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text("Selamat datang, " + viewer.getName(), NamedTextColor.GRAY),
                    Title.Times.times(Duration.ofMillis(600), Duration.ofMillis(stay), Duration.ofMillis(700))));
            viewer.playSound(viewer.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.3f);
        }
        cam(lerp(-10, 0, g), lerp(7, 1.5, g), lerp(16, camZ, g), 0, lerp(5, 1.1, g), 0);
        if (t % 4 == 0) fx(Particle.END_ROD, 0, 2, 0, 14, 5, 2.5, 4, 0.02);
        if (t % 10 == 0) launchRandomBurst();
    }

    /** Menyiapkan member ke-k: buat NPC dengan skinnya. */
    private void setup(int k) {
        removeNpc();
        cur = k;
        Member m = list.get(k);
        sd = (k % 2 == 0) ? 1 : -1;
        drop = (k % 3 == 1);
        emote = k % 6;
        blind(30);

        double sx = drop ? 0 : -sd * jarak;
        double sy = drop ? tinggi : 0;
        float yaw = drop ? 0f : (float) (-90.0 * sd);

        Location loc = new Location(world, stage.getX() + sx, stage.getY() + sy, stage.getZ(), yaw, 0f);
        npc = spawnMannequin(m, loc, k);
        cam(0, 2.0, 7.2, 0, 1.1, 0);
    }

    /** Adegan masuk: berjalan atau jatuh dari langit. */
    private void entry(int lt) {
        if (drop) {
            if (lt < jatuh) {
                double f = (double) lt / jatuh;
                double y = tinggi * (1 - f * f);
                npcTo(0, y, 0, 0f, 0f);
                if (lt == 0) viewer.playSound(viewer.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 1f, 0.6f);
                if (lt % 2 == 0) npc.swingMainHand();
                else npc.swingOffHand();
                cam(0, 2.0, 7.2, 0, Math.min(y * 0.55 + 1.1, 9), 0);
            } else {
                int s = lt - jatuh;
                if (s == 0) {
                    viewer.playSound(viewer.getLocation(), Sound.ENTITY_GENERIC_BIG_FALL, 2f, 0.7f);
                    fx(Particle.CLOUD, 0, 0.2, 0, 130, 1.2, 0.1, 1.2, 0.12);
                    fx(Particle.SMOKE, 0, 0.2, 0, 30, 1, 0.1, 1, 0.05);
                    fx(Particle.EXPLOSION, 0, 0.3, 0, 4, 1, 0.2, 1, 0);
                }
                npcTo(0, 0, 0, 0f, 0f);
                double shk = Math.max(0, 1 - s / 9.0) * 0.2;
                double b = ease(s / 20.0);
                cam((rnd.nextDouble() - 0.5) * shk * 2, lerp(2.0, 1.5, b) + (rnd.nextDouble() - 0.5) * shk * 2,
                        lerp(7.2, camZ, b), 0, 1.1, 0);
            }
        } else {
            double f = (double) lt / jalan;
            double x = -sd * jarak * (1 - f);
            npcTo(x, 0, 0, (float) (-90.0 * sd), 0f);
            cam(x * 0.55, 1.5, camZ, x, 1.05, 0);
            if (lt % 2 == 0) fx(Particle.CLOUD, x, 0.1, 0, 2, 0.2, 0, 0.2, 0.01);
        }
    }

    /** Adegan bergaya: emote, kartu nama, kamera mendekat, ledakan kembang api. */
    private void pose(int pt) {
        Member m = list.get(cur);
        if (pt == 0) celebrate(m);
        if (pt % 40 == 0) {
            viewer.sendActionBar(Component.text("MEMBER " + m.number() + " OF " + total + " • " + serverName,
                    NamedTextColor.YELLOW));
        }

        double yoff = Math.sin(Math.min(pt, 12) / 12.0 * Math.PI) * 0.55;
        float yaw = 0f;
        float pitch = 0f;
        switch (emote) {
            case 0 -> { // melambai
                if (pt % 5 == 0) npc.swingMainHand();
            }
            case 1 -> { // bersorak sambil melompat
                yoff += Math.abs(Math.sin(pt / 4.0)) * 0.3;
                if (pt % 4 == 0) npc.swingMainHand();
                if (pt % 4 == 2) npc.swingOffHand();
            }
            case 2 -> { // berputar
                yaw = (float) (pt * 720.0 / pose);
                if (pt % 6 == 0) npc.swingMainHand();
            }
            case 3 -> { // berjoget
                yaw = (float) (Math.sin(pt / 3.0) * 25);
                yoff += Math.abs(Math.sin(pt / 2.5)) * 0.12;
                if (pt % 4 == 0) sneak(true);
                if (pt % 4 == 2) sneak(false);
            }
            case 4 -> { // pamer otot
                pitch = (float) (Math.sin(pt / 3.0) * 20);
                yoff += Math.abs(Math.sin(pt / 3.5)) * 0.1;
                if (pt % 8 == 0) sneak(true);
                if (pt % 8 == 4) sneak(false);
                if (pt % 6 == 0) npc.swingMainHand();
            }
            default -> { // jumping jack
                yoff += Math.abs(Math.sin(pt / 3.0)) * 0.35;
                if (pt % 3 == 0) npc.swingMainHand();
                if (pt % 6 == 3) npc.swingOffHand();
            }
        }
        if (pt == pose - 1) sneak(false);
        npcTo(0, yoff, 0, yaw, pitch);

        // partikel saat tiba di tempat emote: gelombang debu dan kilau
        if (pt < 10) {
            double rr = 0.4 + pt * 0.28;
            for (int i = 0; i < 24; i++) {
                double ang = i * Math.PI * 2 / 24;
                fx(Particle.CLOUD, Math.cos(ang) * rr, 0.1, Math.sin(ang) * rr, 1, 0, 0.05, 0, 0.01);
            }
            fx(Particle.END_ROD, 0, 0.3, 0, 8, rr * 0.6, 0.2, rr * 0.6, 0.02);
        }
        // lampu sorot menyinari karakter
        if (pt >= 2) {
            beam(3, 10, -3, 0, 0.3, 0, 1.6, 12);
            beam(-3.5, 10, -2.5, 0, 0.3, 0, 1.6, 12);
        }

        // kamera mendekat lalu pelan-pelan mendorong maju
        double a = (double) pt / pose;
        double f = ease(pt / 18.0);
        double px = 0.6 * sd * (1 - a);
        double z = 4.3 - 0.55 * a;
        cam(lerp(0, px, f), lerp(1.5, 1.38, f), lerp(camZ, z, f), 0, 1.1, 0);

        // ledakan kembang api warna-warni: terus-menerus, dan puncaknya di akhir pose
        if (pt % 9 == 4) launchRandomBurst();
        if (pt == pose - 16 || pt == pose - 12 || pt == pose - 8) {
            launchRandomBurst();
            launchRandomBurst();
        }

        // partikel pendukung
        if (pt % 3 == 0) {
            fx(Particle.TOTEM_OF_UNDYING, 0, 1, 0, 14, 0.7, 1, 0.7, 0.3);
            fx(Particle.NOTE, 0, 2.3, 0, 2, 0.6, 0.3, 0.6, 0);
        }
        if (pt % 2 == 0) {
            fx(Particle.FIREWORK, 0, 0.4, 0, 6, 0.9, 0.2, 0.9, 0.12);
            double ang = pt * 0.45;
            double hh = (pt % 24) / 10.0;
            fx(Particle.END_ROD, Math.cos(ang) * 1.3, hh, Math.sin(ang) * 1.3, 2, 0.03, 0.03, 0.03, 0);
            fx(Particle.SOUL_FIRE_FLAME, Math.cos(ang + Math.PI) * 1.3, hh, Math.sin(ang + Math.PI) * 1.3,
                    2, 0.03, 0.03, 0.03, 0);
        } else {
            fx(Particle.END_ROD, 0, 1.2, 0, 12, 0.5, 0.8, 0.5, 0.08);
            viewer.spawnParticle(Particle.DUST, stage.getX(), stage.getY() + 1.2, stage.getZ(), 20,
                    0.8, 1, 0.8, 0, new Particle.DustOptions(PALETTE[rnd.nextInt(PALETTE.length - 1)], 1.3f));
        }
    }

    /** Awal pose: judul, kartu nama, suara, dan ledakan kembang api pertama. */
    private void celebrate(Member m) {
        viewer.showTitle(Title.title(
                Component.text("[" + m.number() + "] " + m.name(), NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("“" + m.quote() + "”", NamedTextColor.WHITE),
                Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(pose * 50L), Duration.ofMillis(500))));
        viewer.playSound(viewer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
        fx(Particle.TOTEM_OF_UNDYING, 0, 1, 0, 160, 0.6, 0.9, 0.6, 0.4);
        fx(Particle.FIREWORK, 0, 1, 0, 100, 0.5, 0.8, 0.5, 0.15);
        for (int i = 0; i < 4; i++) launchRandomBurst();
    }

    /** Partikel halus di seluruh aula. */
    private void ambient() {
        fx(Particle.END_ROD, 0, 9, 0, 10, 10, 2, 7, 0.01);
        fx(Particle.ENCHANT, 0, 3, 0, 25, 6, 2, 5, 0.6);
        fx(Particle.GLOW, 0, 4, 0, 6, 7, 3, 5, 0.02);
    }

    // ------------------------------------------- ledakan kembang api

    private void launchRandomBurst() {
        launchBurst(rnd.nextDouble() * 7 - 3.5, 1.8 + rnd.nextDouble() * 2.2, rnd.nextDouble() * 3 - 1.5);
    }

    /** Ledakan bola atau cincin dengan dua warna acak, mirip kembang api Minecraft. */
    private void launchBurst(double dx, double dy, double dz) {
        int n = 56;
        double[][] dirs = new double[n][];
        boolean ring = rnd.nextInt(4) == 0;
        double[] axis = randomUnit();
        double[] u = cross(axis, Math.abs(axis[1]) < 0.9 ? new double[]{0, 1, 0} : new double[]{1, 0, 0});
        normalize(u);
        double[] v = cross(axis, u);
        for (int i = 0; i < n; i++) {
            if (ring) {
                double ang = i * 2 * Math.PI / n;
                dirs[i] = new double[]{
                        u[0] * Math.cos(ang) + v[0] * Math.sin(ang),
                        u[1] * Math.cos(ang) + v[1] * Math.sin(ang),
                        u[2] * Math.cos(ang) + v[2] * Math.sin(ang)};
            } else {
                dirs[i] = randomUnit();
            }
        }
        Color c1 = PALETTE[rnd.nextInt(PALETTE.length)];
        Color c2 = PALETTE[rnd.nextInt(PALETTE.length)];
        bursts.add(new Burst(stage.getX() + dx, stage.getY() + dy, stage.getZ() + dz, dirs,
                new Color[]{c1, c2}, 1.8 + rnd.nextDouble() * 1.2));
        Location at = new Location(world, stage.getX() + dx, stage.getY() + dy, stage.getZ() + dz);
        viewer.playSound(at, rnd.nextBoolean() ? Sound.ENTITY_FIREWORK_ROCKET_BLAST
                : Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 1f, 0.9f + rnd.nextFloat() * 0.3f);
        viewer.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 0.8f, 1f);
    }

    private void tickBursts() {
        Iterator<Burst> it = bursts.iterator();
        while (it.hasNext()) {
            Burst b = it.next();
            b.age++;
            if (b.age > Burst.LIFE) {
                it.remove();
                continue;
            }
            double r = b.reach * (1 - Math.exp(-b.age / 5.0));
            double sag = 0.012 * b.age * b.age;
            float size = (float) Math.max(0.6, 1.7 - b.age * 0.045);
            for (int i = 0; i < b.dirs.length; i++) {
                double[] d = b.dirs[i];
                double px = b.x + d[0] * r;
                double py = b.y + d[1] * r - sag;
                double pz = b.z + d[2] * r;
                viewer.spawnParticle(Particle.DUST, px, py, pz, 1, 0, 0, 0, 0,
                        new Particle.DustOptions(b.cols[i % 2], size));
                if (i % 8 == 0 && b.age < Burst.LIFE - 6) {
                    viewer.spawnParticle(Particle.END_ROD, px, py, pz, 1, 0, 0, 0, 0);
                }
            }
        }
    }

    private double[] randomUnit() {
        double[] d = {rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()};
        normalize(d);
        return d;
    }

    private static void normalize(double[] d) {
        double len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
        if (len < 1e-9) {
            d[0] = 0;
            d[1] = 1;
            d[2] = 0;
            return;
        }
        d[0] /= len;
        d[1] /= len;
        d[2] /= len;
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{
                a[1] * b[2] - a[2] * b[1],
                a[2] * b[0] - a[0] * b[2],
                a[0] * b[1] - a[1] * b[0]};
    }

    // --------------------------------------------- finale: semua berkumpul

    private static final class Crowd {
        Mannequin m;
        double sx, sz, tx, tz;
        int delay;
        boolean arrived;
    }

    private void buildCrowd() {
        int n = list.size();
        List<Member> pick = new ArrayList<>();
        if (n <= crowdMax) pick.addAll(list);
        else for (int i = 0; i < crowdMax; i++) pick.add(list.get(i * n / crowdMax));
        Collections.shuffle(pick, rnd);
        int per = 8;
        for (int i = 0; i < pick.size(); i++) {
            int r = i / per;
            int c = i % per;
            int inRow = Math.min(per, pick.size() - r * per);
            Crowd cw = new Crowd();
            cw.tx = (c - (inRow - 1) / 2.0) * 1.15 + ((r % 2 == 1 && inRow == per) ? 0.55 : 0);
            cw.tz = -1.8 + r * 1.3;
            cw.sx = cw.tx + (rnd.nextDouble() - 0.5) * 2;
            cw.sz = -crowdDist - r * 1.2 - rnd.nextDouble();
            cw.delay = rnd.nextInt(32);
            cw.m = spawnMannequin(pick.get(i),
                    new Location(world, stage.getX() + cw.sx, stage.getY(), stage.getZ() + cw.sz, 0f, 0f), i);
            crowd.add(cw);
        }
    }

    private void removeCrowd() {
        for (Crowd c : crowd) {
            if (c.m != null && c.m.isValid()) c.m.remove();
        }
        crowd.clear();
    }

    /** Semua member berjalan masuk dan berkumpul, kamera naik, lampu sorot menyapu, konfeti turun. */
    private void finale(int ft) {
        double ts = ft / 20.0;
        if (ft == 0) {
            removeNpc();
            blind(30);
            buildCrowd();
            viewer.playSound(viewer.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        }
        for (int k = 0; k < crowd.size(); k++) {
            Crowd c = crowd.get(k);
            double p = Math.max(0, Math.min(1, (ft - c.delay) / 64.0));
            double x = c.sx + (c.tx - c.sx) * p;
            double z = c.sz + (c.tz - c.sz) * p;
            double y = 0;
            if (p > 0 && p < 1) {
                y = Math.abs(Math.sin(ft * 0.45 + k)) * 0.04;
            } else if (p >= 1) {
                if (!c.arrived) {
                    c.arrived = true;
                    viewer.spawnParticle(Particle.CLOUD, stage.getX() + x, stage.getY() + 0.1, stage.getZ() + z,
                            10, 0.4, 0.05, 0.4, 0.04);
                }
                if (ts > 5.6) {
                    y = Math.abs(Math.sin(ts * 6 + k * 0.5)) * 0.4;
                    if (ft % 4 == k % 4) c.m.swingMainHand();
                } else {
                    if (k % 5 == 2) y = Math.abs(Math.sin(ts * 5 + k)) * 0.25;
                    if (k % 3 == 0 && (ft + k) % 10 == 0) c.m.swingMainHand();
                }
            }
            c.m.teleport(new Location(world, stage.getX() + x, stage.getY() + y, stage.getZ() + z, 0f, 0f));
        }

        // kamera: rendah di depan, lalu naik memperlihatkan kerumunan dari atas
        double a = ease(ts / 4.0);
        double b = ease((ts - 3.6) / 5.0);
        cam(Math.sin(b * 1.2) * 2.5 * b, lerp(1.1, 1.8, a) + b * 6.2,
                lerp(camZ + 2.7, camZ + 1.2, a) - b * 2.2, 0, lerp(1.3, 0.9, b), -1 + b);

        if (ft == 76) {
            long stay = Math.max(1000, (finaleTicks - 76 - 40) * 50L);
            viewer.showTitle(Title.title(
                    Component.text(serverName, NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text(total + " member", NamedTextColor.WHITE),
                    Title.Times.times(Duration.ofMillis(600), Duration.ofMillis(stay), Duration.ofMillis(800))));
        }
        if (ts > 1.5) {
            for (int s = 0; s < 6; s++) {
                double an = s * 1.0472 + ts * 0.5;
                beam(Math.cos(an) * 6, 10, Math.sin(an) * 3 - 1,
                        Math.cos(an * 1.7) * 1.5, 0.1, Math.sin(an * 1.3) * 1.5 - 0.5, 1.9, 12);
            }
        }
        if (ts > 2 && ft % 7 == 0) launchWideBurst();
        if (ft == 112) {
            viewer.playSound(viewer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
            for (int i = 0; i < 6; i++) launchWideBurst();
        }
        if (ts > 5.4 && confetti.size() < 450) {
            for (int i = 0; i < 6; i++) {
                confetti.add(new double[]{rnd.nextDouble() * 14 - 7, 8 + rnd.nextDouble() * 2,
                        rnd.nextDouble() * 9 - 5, 0.06 + rnd.nextDouble() * 0.05,
                        rnd.nextInt(PALETTE.length), rnd.nextDouble() * 6.28});
            }
        }
        tickConfetti();
        if (ft == finaleTicks - 24) blind(30);
    }

    private void launchWideBurst() {
        launchBurst(rnd.nextDouble() * 14 - 7, 3 + rnd.nextDouble() * 3.5, rnd.nextDouble() * 5 - 3);
    }

    private void tickConfetti() {
        Iterator<double[]> it = confetti.iterator();
        while (it.hasNext()) {
            double[] p = it.next();
            p[1] -= p[3];
            p[0] += Math.sin(p[5] + t * 0.1) * 0.012;
            if (p[1] < 0.05) {
                it.remove();
                continue;
            }
            viewer.spawnParticle(Particle.DUST, stage.getX() + p[0], stage.getY() + p[1], stage.getZ() + p[2],
                    1, 0, 0, 0, 0, new Particle.DustOptions(PALETTE[(int) p[4]], 1.0f));
        }
    }

    /** Lampu sorot: kerucut partikel dari titik di atas menuju target, melebar ke bawah. */
    private void beam(double sx, double sy, double sz, double tx, double ty, double tz, double maxR, int steps) {
        double dx = tx - sx;
        double dy = ty - sy;
        double dz = tz - sz;
        double[] axis = {dx, dy, dz};
        normalize(axis);
        double[] u = cross(axis, Math.abs(axis[1]) < 0.9 ? new double[]{0, 1, 0} : new double[]{1, 0, 0});
        normalize(u);
        double[] v = cross(axis, u);
        Particle.DustOptions opt = new Particle.DustOptions(SPOT, 0.8f);
        for (int i = 2; i <= steps; i++) {
            double f = (double) i / steps;
            double r = maxR * f;
            for (int j = 0; j < 3; j++) {
                double ang = rnd.nextDouble() * Math.PI * 2;
                double rr = r * (0.8 + 0.2 * rnd.nextDouble());
                viewer.spawnParticle(Particle.DUST,
                        stage.getX() + sx + dx * f + (u[0] * Math.cos(ang) + v[0] * Math.sin(ang)) * rr,
                        stage.getY() + sy + dy * f + (u[1] * Math.cos(ang) + v[1] * Math.sin(ang)) * rr,
                        stage.getZ() + sz + dz * f + (u[2] * Math.cos(ang) + v[2] * Math.sin(ang)) * rr,
                        1, 0, 0, 0, 0, opt);
            }
        }
    }

    private static void giveKit(Mannequin mq, int kit) {
        EntityEquipment eq = mq.getEquipment();
        if (eq == null) return;
        int i = Math.floorMod(kit, MAIN.length);
        eq.setItemInMainHand(new ItemStack(MAIN[i]));
        if (SHIELD[i]) eq.setItemInOffHand(new ItemStack(Material.SHIELD));
    }

    /** Membuat NPC Mannequin dengan skin member, hanya terlihat oleh penonton. */
    private Mannequin spawnMannequin(Member m, Location loc, int kit) {
        String nm = m.name().replaceAll("[^!-~]", "");
        if (nm.length() > 16) nm = nm.substring(0, 16);
        ResolvableProfile.Builder pb = ResolvableProfile.resolvableProfile()
                .name(nm)
                .uuid(m.uuid());
        if (m.texture() != null && !m.texture().isEmpty()) {
            pb.addProperty(new ProfileProperty("textures", m.texture(), m.signature()));
        }
        ResolvableProfile profile = pb.build();
        Mannequin mq = world.spawn(loc, Mannequin.class, e -> {
            e.setVisibleByDefault(false);
            e.setGravity(false);
            e.setInvulnerable(true);
            e.setSilent(true);
            e.setPersistent(false);
            e.setImmovable(true);
            e.setDescription(null);
            e.setCustomNameVisible(false);
            e.setProfile(profile);
            giveKit(e, kit);
        });
        viewer.showEntity(plugin, mq);
        return mq;
    }

    // ---------------------------------------------------------- bantu

    private void blind(int ticks) {
        viewer.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, ticks, 0, false, false, false));
    }

    private void sneak(boolean on) {
        if (npc == null) return;
        try {
            npc.setPose(on ? Pose.SNEAKING : Pose.STANDING, true);
        } catch (RuntimeException ignored) {
            // pose tidak didukung, abaikan
        }
    }

    private void removeNpc() {
        if (npc != null && npc.isValid()) npc.remove();
        npc = null;
    }

    private void npcTo(double dx, double dy, double dz, float yaw, float pitch) {
        if (npc == null) return;
        npc.teleport(new Location(world, stage.getX() + dx, stage.getY() + dy, stage.getZ() + dz, yaw, pitch));
    }

    /** Partikel yang hanya terlihat oleh penonton, posisi relatif terhadap panggung. */
    private void fx(Particle p, double dx, double dy, double dz, int count,
                    double ox, double oy, double oz, double extra) {
        viewer.spawnParticle(p, stage.getX() + dx, stage.getY() + dy, stage.getZ() + dz, count, ox, oy, oz, extra);
    }

    /** Pindahkan kamera (mata penonton) ke posisi relatif panggung dan arahkan ke target. */
    private void cam(double ex, double ey, double ez, double tx, double ty, double tz) {
        double dx = tx - ex;
        double dy = ty - ey;
        double dz = tz - ez;
        double hd = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, hd));
        viewer.teleport(new Location(world, stage.getX() + ex, stage.getY() + ey - 1.62, stage.getZ() + ez, yaw, pitch));
    }

    private static double lerp(double a, double b, double f) {
        return a + (b - a) * f;
    }

    private static double ease(double x) {
        double f = Math.max(0, Math.min(1, x));
        return f * f * (3 - 2 * f);
    }
}
