package id.digidaw.opening;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class OpeningPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final List<String> ADMIN_SUB =
            List.of("daftar", "tes", "kutipan", "kecualikan", "sinkron", "panggung", "reset", "reload");

    private record Skin(String name, String texture, String signature) {
    }

    /** Sesi intro yang sedang berjalan, satu per pemain. */
    final Map<UUID, Intro> sessions = new ConcurrentHashMap<>();

    private final Map<UUID, String> quotes = new HashMap<>();
    private final Set<UUID> excluded = new HashSet<>();
    private final Map<UUID, Skin> skins = new HashMap<>();

    private File membersFile;
    private File skinsFile;
    private File dataFile;
    private YamlConfiguration dataYml;

    // sinkron skin dari Mojang
    private final Deque<OfflinePlayer> syncQueue = new ArrayDeque<>();
    private boolean syncing = false;
    private int syncOk = 0;
    private int syncFail = 0;
    private CommandSender syncOwner;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        membersFile = new File(getDataFolder(), "members.yml");
        skinsFile = new File(getDataFolder(), "skins.yml");
        dataFile = new File(getDataFolder(), "data.yml");
        dataYml = YamlConfiguration.loadConfiguration(dataFile);
        loadMemberData();

        PluginCommand cmd = Objects.requireNonNull(getCommand("play"), "perintah play tidak ada di plugin.yml");
        cmd.setExecutor(this);
        cmd.setTabCompleter(this);
        getServer().getPluginManager().registerEvents(this, this);

        for (Player p : Bukkit.getOnlinePlayers()) cacheSkin(p);
        // ambil skin member yang belum tersimpan, pelan-pelan di latar belakang
        Bukkit.getScheduler().runTaskLater(this, () -> startSync(null), 200L);
    }

    @Override
    public void onDisable() {
        for (Intro intro : new ArrayList<>(sessions.values())) {
            intro.finish(true);
        }
    }

    // ------------------------------------------------------------------ data

    private void loadMemberData() {
        quotes.clear();
        excluded.clear();
        skins.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(membersFile);
        ConfigurationSection q = y.getConfigurationSection("kutipan");
        if (q != null) {
            for (String key : q.getKeys(false)) {
                try {
                    quotes.put(UUID.fromString(key), q.getString(key, ""));
                } catch (IllegalArgumentException ignored) {
                    // abaikan baris rusak
                }
            }
        }
        for (String s : y.getStringList("kecualikan")) {
            try {
                excluded.add(UUID.fromString(s));
            } catch (IllegalArgumentException ignored) {
                // abaikan baris rusak
            }
        }
        YamlConfiguration sk = YamlConfiguration.loadConfiguration(skinsFile);
        ConfigurationSection ss = sk.getConfigurationSection("skins");
        if (ss != null) {
            for (String key : ss.getKeys(false)) {
                ConfigurationSection e = ss.getConfigurationSection(key);
                if (e == null || e.getString("texture") == null) continue;
                try {
                    skins.put(UUID.fromString(key),
                            new Skin(e.getString("name", ""), e.getString("texture"), e.getString("signature")));
                } catch (IllegalArgumentException ignored) {
                    // abaikan baris rusak
                }
            }
        }
    }

    private void saveMemberData() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, String> en : quotes.entrySet()) {
            y.set("kutipan." + en.getKey(), en.getValue());
        }
        List<String> ex = new ArrayList<>();
        for (UUID u : excluded) ex.add(u.toString());
        y.set("kecualikan", ex);
        try {
            y.save(membersFile);
        } catch (IOException e) {
            getLogger().warning("Gagal menyimpan members.yml: " + e.getMessage());
        }
    }

    private void saveSkins() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, Skin> en : skins.entrySet()) {
            String p = "skins." + en.getKey() + ".";
            y.set(p + "name", en.getValue().name());
            y.set(p + "texture", en.getValue().texture());
            if (en.getValue().signature() != null) y.set(p + "signature", en.getValue().signature());
        }
        try {
            y.save(skinsFile);
        } catch (IOException e) {
            getLogger().warning("Gagal menyimpan skins.yml: " + e.getMessage());
        }
    }

    private void saveData() {
        try {
            dataYml.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Gagal menyimpan data.yml: " + e.getMessage());
        }
    }

    Location stage() {
        String w = getConfig().getString("stage.world");
        if (w == null) return null;
        World world = Bukkit.getWorld(w);
        if (world == null) return null;
        return new Location(world,
                getConfig().getDouble("stage.x"),
                getConfig().getDouble("stage.y"),
                getConfig().getDouble("stage.z"));
    }

    // ---------------------------------------------------- daftar member

    /**
     * Semua pemain yang pernah masuk ke server menjadi member.
     * Nomor member mengikuti urutan pertama kali masuk (1 = paling awal).
     */
    List<Member> buildMembers(int limit) {
        Map<UUID, OfflinePlayer> all = new LinkedHashMap<>();
        for (OfflinePlayer op : Bukkit.getOfflinePlayers()) all.put(op.getUniqueId(), op);
        for (Player p : Bukkit.getOnlinePlayers()) all.putIfAbsent(p.getUniqueId(), p);

        boolean skipBan = getConfig().getBoolean("lewati-diblokir", true);
        List<OfflinePlayer> ps = new ArrayList<>();
        for (OfflinePlayer op : all.values()) {
            if (op.getName() == null) continue;
            if (!op.isOnline() && !op.hasPlayedBefore()) continue;
            if (excluded.contains(op.getUniqueId())) continue;
            if (skipBan && op.isBanned()) continue;
            ps.add(op);
        }
        ps.sort(Comparator.comparingLong(OfflinePlayer::getFirstPlayed)
                .thenComparing(op -> op.getName().toLowerCase()));

        String template = getConfig().getString("kutipan-default", "Bergabung sejak {tanggal}");
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("id-ID"));
        List<Member> out = new ArrayList<>();
        int number = 1;
        for (OfflinePlayer op : ps) {
            UUID id = op.getUniqueId();
            String quote = quotes.get(id);
            if (quote == null || quote.isBlank()) {
                long first = op.getFirstPlayed();
                String date = first <= 0 ? "-" : Instant.ofEpochMilli(first).atZone(ZoneId.systemDefault())
                        .toLocalDate().format(fmt);
                quote = template.replace("{tanggal}", date);
            }
            Skin sk = skins.get(id);
            out.add(new Member(id, op.getName(), number++, quote,
                    sk == null ? null : sk.texture(), sk == null ? null : sk.signature()));
        }

        String urutan = getConfig().getString("urutan", "bergabung");
        if (urutan.equalsIgnoreCase("nama")) {
            out.sort(Comparator.comparing(m -> m.name().toLowerCase()));
        } else if (urutan.equalsIgnoreCase("acak")) {
            Collections.shuffle(out);
        }
        if (limit > 0 && out.size() > limit) out = new ArrayList<>(out.subList(0, limit));
        int max = getConfig().getInt("maksimal", 0);
        if (max > 0 && out.size() > max) out = new ArrayList<>(out.subList(0, max));
        return out;
    }

    private OfflinePlayer findPlayer(String name) {
        Player on = Bukkit.getPlayerExact(name);
        if (on != null) return on;
        for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
            if (name.equalsIgnoreCase(op.getName())) return op;
        }
        return null;
    }

    // ------------------------------------------------------------- skin

    private static ProfileProperty textures(PlayerProfile profile) {
        for (ProfileProperty pr : profile.getProperties()) {
            if (pr.getName().equals("textures")) return pr;
        }
        return null;
    }

    private void cacheSkin(Player p) {
        ProfileProperty tx = textures(p.getPlayerProfile());
        if (tx == null) return;
        Skin old = skins.get(p.getUniqueId());
        if (old != null && tx.getValue().equals(old.texture())) return;
        skins.put(p.getUniqueId(), new Skin(p.getName(), tx.getValue(), tx.getSignature()));
        saveSkins();
    }

    /** Mengambil skin member yang belum tersimpan dari Mojang, satu per satu. */
    private void startSync(CommandSender who) {
        if (syncing) {
            if (who != null) msg(who, "Sinkron skin sedang berjalan.", NamedTextColor.YELLOW);
            return;
        }
        syncQueue.clear();
        for (Member m : buildMembers(0)) {
            if (!skins.containsKey(m.uuid())) syncQueue.add(Bukkit.getOfflinePlayer(m.uuid()));
        }
        if (syncQueue.isEmpty()) {
            if (who != null) msg(who, "Semua member sudah punya skin tersimpan.", NamedTextColor.GREEN);
            return;
        }
        syncing = true;
        syncOwner = who;
        syncOk = 0;
        syncFail = 0;
        if (who != null) {
            msg(who, "Mengambil skin " + syncQueue.size() + " member dari Mojang, mohon tunggu...",
                    NamedTextColor.YELLOW);
        }
        syncStep();
    }

    private void syncStep() {
        OfflinePlayer op = syncQueue.poll();
        if (op == null) {
            syncing = false;
            getLogger().info("Sinkron skin selesai: " + syncOk + " berhasil, " + syncFail + " tidak ditemukan.");
            if (syncOwner != null) {
                msg(syncOwner, "Sinkron skin selesai: " + syncOk + " berhasil, " + syncFail
                        + " tidak ditemukan (akun non-premium).", NamedTextColor.GREEN);
            }
            return;
        }
        try {
            Bukkit.createProfile(op.getUniqueId(), op.getName()).update().whenComplete((res, err) ->
                    Bukkit.getScheduler().runTask(this, () -> {
                        ProfileProperty tx = (err == null && res != null) ? textures(res) : null;
                        if (tx != null) {
                            skins.put(op.getUniqueId(), new Skin(op.getName(), tx.getValue(), tx.getSignature()));
                            saveSkins();
                            syncOk++;
                        } else {
                            syncFail++;
                        }
                        Bukkit.getScheduler().runTaskLater(this, this::syncStep, 30L);
                    }));
        } catch (RuntimeException ex) {
            syncFail++;
            Bukkit.getScheduler().runTaskLater(this, this::syncStep, 2L);
        }
    }

    // -------------------------------------------- simpan dan pulihkan pemain

    void saveRestore(Player p) {
        Location l = p.getLocation();
        String k = "restore." + p.getUniqueId();
        dataYml.set(k + ".world", l.getWorld().getName());
        dataYml.set(k + ".x", l.getX());
        dataYml.set(k + ".y", l.getY());
        dataYml.set(k + ".z", l.getZ());
        dataYml.set(k + ".yaw", (double) l.getYaw());
        dataYml.set(k + ".pitch", (double) l.getPitch());
        dataYml.set(k + ".mode", p.getGameMode().name());
        saveData();
    }

    boolean restore(Player p) {
        String k = "restore." + p.getUniqueId();
        if (!dataYml.contains(k)) return false;
        try {
            p.setGameMode(GameMode.valueOf(dataYml.getString(k + ".mode", "SURVIVAL")));
        } catch (IllegalArgumentException ex) {
            p.setGameMode(GameMode.SURVIVAL);
        }
        World w = Bukkit.getWorld(dataYml.getString(k + ".world", ""));
        if (w != null) {
            p.teleport(new Location(w,
                    dataYml.getDouble(k + ".x"), dataYml.getDouble(k + ".y"), dataYml.getDouble(k + ".z"),
                    (float) dataYml.getDouble(k + ".yaw"), (float) dataYml.getDouble(k + ".pitch")));
        }
        dataYml.set(k, null);
        saveData();
        return true;
    }

    // ------------------------------------------------------------- event

    @EventHandler
    public void onJoin(PlayerJoinEvent ev) {
        Player p = ev.getPlayer();
        cacheSkin(p);
        if (!sessions.containsKey(p.getUniqueId()) && restore(p)) return;
        if (getConfig().getBoolean("otomatis-pemain-baru") && !p.hasPlayedBefore()) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (p.isOnline()) startIntro(p, 0);
            }, 60L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent ev) {
        Intro intro = sessions.get(ev.getPlayer().getUniqueId());
        if (intro != null) intro.finish(true);
    }

    // ----------------------------------------------------------- perintah

    private static void msg(CommandSender s, String text, NamedTextColor color) {
        s.sendMessage(Component.text(text, color));
    }

    /** Ambil hanya member yang sedang online; pemain offline tidak dihitung di opening. */
    private List<Member> buildOnlineMembers(int limit) {
        Map<UUID, Member> known = new HashMap<>();
        for (Member member : buildMembers(0)) known.put(member.uuid(), member);

        List<Member> online = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (excluded.contains(player.getUniqueId())) continue;
            Member member = known.get(player.getUniqueId());
            if (member == null) {
                String template = getConfig().getString("kutipan-default", "Bergabung sejak {tanggal}");
                member = new Member(player.getUniqueId(), player.getName(), 0,
                        template.replace("{tanggal}", "-"), null, null);
            }
            online.add(member);
        }

        String order = getConfig().getString("urutan", "bergabung");
        if (order.equalsIgnoreCase("nama")) {
            online.sort(Comparator.comparing(m -> m.name().toLowerCase(Locale.ROOT)));
        } else if (order.equalsIgnoreCase("acak")) {
            Collections.shuffle(online);
        } else {
            online.sort(Comparator.comparingLong(m -> Bukkit.getOfflinePlayer(m.uuid()).getFirstPlayed()));
        }

        int max = getConfig().getInt("maksimal", 0);
        int cap = limit > 0 ? limit : max;
        if (cap > 0 && online.size() > cap) online = new ArrayList<>(online.subList(0, cap));

        List<Member> numbered = new ArrayList<>();
        for (int i = 0; i < online.size(); i++) {
            Member m = online.get(i);
            numbered.add(new Member(m.uuid(), m.name(), i + 1, m.quote(), m.texture(), m.signature()));
        }
        return numbered;
    }

    private void startIntro(Player p, int limit) {
        if (sessions.containsKey(p.getUniqueId())) {
            msg(p, "Kamu sedang menonton intro. Ketik /play stop untuk berhenti.", NamedTextColor.RED);
            return;
        }
        Location stage = stage();
        if (stage == null) {
            msg(p, "Panggung belum diatur. Admin: berdiri di tengah panggung lalu ketik /play panggung",
                    NamedTextColor.RED);
            return;
        }
        List<Member> list = buildOnlineMembers(limit);
        if (list.isEmpty()) {
            msg(p, "Tidak ada pemain online yang bisa ditampilkan.", NamedTextColor.RED);
            return;
        }
        if (p.hasPermission("digidaw.opening.admin")) {
            long tanpaSkin = list.stream().filter(m -> m.texture() == null).count();
            if (tanpaSkin > 0) {
                msg(p, tanpaSkin + " pemain online belum punya skin tersimpan. "
                        + "Ketik /play sinkron untuk mengambilnya.", NamedTextColor.YELLOW);
            }
        }
        new Intro(this, p, stage, list).start();
    }

    /** OP/admin memulai satu sesi sinematik untuk setiap pemain online, termasuk dirinya sendiri. */
    private void startIntroForEveryone() {
        Location stage = stage();
        if (stage == null) {
            msg(Bukkit.getConsoleSender(), "Panggung belum diatur. Atur dengan /play panggung.", NamedTextColor.RED);
            return;
        }
        List<Member> list = buildOnlineMembers(0);
        if (list.isEmpty()) {
            getLogger().info("Tidak ada pemain online yang bisa ditampilkan.");
            return;
        }
        int started = 0;
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (sessions.containsKey(target.getUniqueId())) continue;
            new Intro(this, target, stage.clone(), list).start();
            started++;
        }
        for (Player target : Bukkit.getOnlinePlayers()) {
            target.sendMessage(Component.text("Opening dimulai untuk " + list.size() + " pemain online.",
                    NamedTextColor.GREEN));
        }
        getLogger().info("Opening dimulai untuk " + list.size() + " pemain online; sesi baru: " + started + ".");
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "mulai" : a[0].toLowerCase();
        if (ADMIN_SUB.contains(sub) && !s.hasPermission("digidaw.opening.admin")) {
            msg(s, "Hanya OP yang boleh memakai perintah ini.", NamedTextColor.RED);
            return true;
        }
        switch (sub) {
            case "mulai" -> {
                if (s.hasPermission("digidaw.opening.admin")) {
                    startIntroForEveryone();
                } else if (s instanceof Player p) {
                    startIntro(p, 0);
                } else {
                    msg(s, "Perintah ini hanya bisa dipakai pemain.", NamedTextColor.RED);
                }
            }
            case "tes" -> {
                if (!(s instanceof Player p)) {
                    msg(s, "Perintah ini hanya bisa dipakai pemain.", NamedTextColor.RED);
                    return true;
                }
                int n = (a.length >= 2 && a[1].matches("\\d{1,4}")) ? Integer.parseInt(a[1]) : 3;
                startIntro(p, Math.max(1, n));
            }
            case "stop" -> {
                if (s instanceof Player p && sessions.containsKey(p.getUniqueId())) {
                    sessions.get(p.getUniqueId()).finish(true);
                } else {
                    msg(s, "Kamu tidak sedang menonton intro.", NamedTextColor.RED);
                }
            }
            case "panggung" -> {
                if (!(s instanceof Player p)) {
                    msg(s, "Perintah ini hanya bisa dipakai pemain.", NamedTextColor.RED);
                    return true;
                }
                Location l = p.getLocation();
                getConfig().set("stage.world", l.getWorld().getName());
                getConfig().set("stage.x", Math.floor(l.getX()) + 0.5);
                getConfig().set("stage.y", l.getY());
                getConfig().set("stage.z", Math.floor(l.getZ()) + 0.5);
                saveConfig();
                msg(s, "Tengah panggung disimpan di lokasimu sekarang.", NamedTextColor.GREEN);
            }
            case "reset" -> {
                for (Intro intro : new ArrayList<>(sessions.values())) intro.finish(true);
                msg(s, "Semua sesi intro dihentikan.", NamedTextColor.GREEN);
            }
            case "reload" -> {
                reloadConfig();
                loadMemberData();
                msg(s, "Konfigurasi dimuat ulang.", NamedTextColor.GREEN);
            }
            case "sinkron" -> startSync(s);
            case "kutipan" -> {
                if (a.length < 2) {
                    msg(s, "Pakai: /play kutipan [nama] [teks]  (tanpa teks = hapus kutipan)", NamedTextColor.RED);
                    return true;
                }
                OfflinePlayer op = findPlayer(a[1]);
                if (op == null) {
                    msg(s, "Pemain itu belum pernah masuk ke server.", NamedTextColor.RED);
                    return true;
                }
                if (a.length == 2) {
                    quotes.remove(op.getUniqueId());
                    msg(s, "Kutipan " + op.getName() + " dihapus, kembali ke teks bawaan.", NamedTextColor.GREEN);
                } else {
                    quotes.put(op.getUniqueId(), String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
                    msg(s, "Kutipan " + op.getName() + " disimpan.", NamedTextColor.GREEN);
                }
                saveMemberData();
            }
            case "kecualikan" -> {
                OfflinePlayer op = a.length >= 2 ? findPlayer(a[1]) : null;
                if (op == null) {
                    msg(s, "Pakai: /play kecualikan [nama]  (ketik lagi untuk membatalkan)", NamedTextColor.RED);
                    return true;
                }
                if (excluded.remove(op.getUniqueId())) {
                    msg(s, op.getName() + " ikut ditampilkan lagi.", NamedTextColor.GREEN);
                } else {
                    excluded.add(op.getUniqueId());
                    msg(s, op.getName() + " tidak akan ditampilkan di intro.", NamedTextColor.GREEN);
                }
                saveMemberData();
            }
            case "daftar" -> {
                List<Member> list = buildMembers(0);
                if (list.isEmpty()) {
                    msg(s, "Belum ada member yang tercatat di server.", NamedTextColor.RED);
                    return true;
                }
                long skin = list.stream().filter(m -> m.texture() != null).count();
                msg(s, "Total " + list.size() + " member, " + skin + " sudah punya skin tersimpan.",
                        NamedTextColor.GREEN);
                int shown = 0;
                for (Member m : list) {
                    if (shown++ >= 20) break;
                    msg(s, "#" + m.number() + " " + m.name() + " - " + m.quote()
                            + (m.texture() != null ? "" : " (belum ada skin)"), NamedTextColor.YELLOW);
                }
                if (list.size() > 20) msg(s, "...dan " + (list.size() - 20) + " member lainnya.", NamedTextColor.GRAY);
            }
            default -> msg(s, "Perintah tidak dikenal. Ketik /play atau /play stop.", NamedTextColor.RED);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        boolean admin = s.hasPermission("digidaw.opening.admin");
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            out.add("stop");
            if (admin) out.addAll(ADMIN_SUB);
        } else if (a.length == 2 && admin
                && (a[0].equalsIgnoreCase("kutipan") || a[0].equalsIgnoreCase("kecualikan"))) {
            String prefix = a[1].toLowerCase();
            for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                if (op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) out.add(op.getName());
                if (out.size() >= 30) break;
            }
            return out;
        }
        String prefix = a[a.length - 1].toLowerCase();
        out.removeIf(x -> !x.toLowerCase().startsWith(prefix));
        return out;
    }
}
