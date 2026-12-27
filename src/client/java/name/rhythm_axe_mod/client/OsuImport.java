package name.rhythm_axe_mod.client;

import com.google.gson.*;
import name.rhythm_axe_mod.music.OsuFile;
import net.minecraft.nbt.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class OsuImport {
    private static final Identifier INDEX = Identifier.parse("rhythm_axe:maps");
    private static Identifier key(String id) { return Identifier.parse("rhythm_axe:maps." + id); }

    public static void check(MinecraftServer server, String id) {
        if (!id.matches("[a-z0-9_]{1,64}") || id.equals("editor"))
            throw new IllegalArgumentException("ID 限 1～64 位小写字母、数字和下划线，保留 editor");
        var storage = server.getCommandStorage();
        // 判据与数据包一致（editor/open、start_of_game、index_sync 都看 id 键）：
        // 只看 storage 非空会把「删谱面后残留的字段」误判成占用 —— 删进回收站就再也导不进同 ID 了。
        if (storage.get(key(id)).contains("id") || id.equals(storage.get(key("editor")).getStringOr("mapid", "")))
            throw new IllegalArgumentException("谱面 ID 已占用，请修改");
        if (!storage.get(INDEX).contains("index") && server.getScoreboard().getObjective("editor") == null)
            throw new IllegalArgumentException("请进入节奏地图存档");
    }

    public static void save(MinecraftServer server, ServerPlayer player, String id, OsuFile file,
                            OsuFile.Chart chart, int audioMs, boolean audio) {
        if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player))
            throw new IllegalArgumentException("只有管理员可以导入 osz 谱面");
        check(server, id);
        var map = new CompoundTag();
        map.putString("id", id);
        var title = new CompoundTag();
        title.putString("text", file.title());
        map.put("title", title);
        map.putString("artist", file.artist());
        map.putString("charter", player.getName().getString());
        map.putString("osu_creator", file.creator());
        map.putString("osu_version", file.difficulty());
        if (audio) map.putString("music", "rhythm_axe:rhythm_axe." + id);
        map.putInt("preview_start", Math.max(0, Math.round(file.preview() / 50f)));
        map.putInt("preview_len", 200);
        map.putInt("health", 10);
        map.putInt("player_count", 1);
        map.putBoolean("teleport", true);
        map.putDouble("spawn_x", player.getX());
        map.putDouble("spawn_y", player.getY());
        map.putDouble("spawn_z", player.getZ());
        map.putDouble("spawn_pitch", player.getXRot());
        map.putDouble("spawn_yaw", player.getYRot());
        map.put("notes", new ListTag());
        map.put("events", new ListTag());
        writeTiming(map,chart,audioMs);
        var storage = server.getCommandStorage();
        var maps = storage.get(INDEX).copy();
        var index = maps.getList("index").orElseGet(ListTag::new);
        if (!index.contains(StringTag.valueOf(id))) index.add(StringTag.valueOf(id));
        maps.put("index", index);
        storage.set(key(id), map);
        storage.set(INDEX, maps);
    }

    public static void writeTiming(CompoundTag map, OsuFile.Chart chart, int audioMs) {
        map.putInt("music_offset",chart.offset());
        var list = new ListTag();
        for (var row : chart.segments()) {
            var p = new CompoundTag();
            p.putInt("time", row.tick());
            if (row.anchored()) {
                p.putDouble("music_time", row.red().ms());
                p.putInt("compensation", row.policy());
            }
            p.putDouble("bpm", 60000 / row.red().beat());
            p.putInt("tpb", row.tpb());
            p.putInt("bpb", row.red().meter());
            p.putBoolean("skip_bar", row.red().skip());
            p.putInt("judgement_scale", 1);
            list.add(p);
        }
        map.put("timing_points", list);
        if (audioMs > 0) map.putInt("end_time", Math.max(chart.segments().getLast().tick() + 1,
                (int)Math.ceil(chart.grid().tick(audioMs + chart.offset()))));
    }

    private static String ffmpeg(Path game) throws IOException {
        Path local = game.resolve("config/rhythm_axe_mod/ffmpeg.exe");
        if (Files.isRegularFile(local)) return local.toString();
        String app = System.getenv("APPDATA");
        if (app != null && Files.isDirectory(Path.of(app, "Python"))) {
            try (var paths = Files.find(Path.of(app, "Python"), 7, (p, a) -> a.isRegularFile()
                    && p.endsWith("binaries/" + p.getFileName()) && p.toString().contains("imageio_ffmpeg")
                    && p.getFileName().toString().matches("ffmpeg-win-.*\\.exe"))) {
                var exe = paths.findFirst();
                if (exe.isPresent()) return exe.get().toString();
            }
        }
        return "ffmpeg";
    }

    /** Ogg Vorbis 的采样率及末页 granule position，用于填写谱面结束时间。 */
    static int duration(byte[] data) throws IOException {
        var b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0, rate = 0;
        long samples = 0;
        while (pos + 27 <= data.length && b.getInt(pos) == 0x5367674f) {
            int count = data[pos + 26] & 255;
            int start = pos + 27 + count;
            if (start > data.length) throw new IOException("音频页损坏");
            if (pos == 0) {
                if (start + 16 > data.length || b.getInt(start) != 0x726f7601)
                    throw new IOException("需要 Ogg Vorbis");
                rate = b.getInt(start + 12);
            }
            samples = Math.max(samples, b.getLong(pos + 6));
            int end = start;
            for (int i = pos + 27; i < start; i++) end += data[i] & 255;
            pos = end;
        }
        if (rate <= 0 || samples <= 0 || pos != data.length) throw new IOException("无效的 Vorbis 音频");
        return (int)Math.ceil(samples * 1000.0 / rate);
    }

    public static int audio(Path game, String id, OsuFile file) throws Exception {
        Path assets = game.resolve("resourcepacks/rhythm_axe 节奏地图资源包/assets/rhythm_axe");
        Path config = assets.resolve("sounds.json");
        Path output = assets.resolve("sounds/" + id + ".ogg");
        String original = Files.readString(config);
        var sounds = JsonParser.parseString(original).getAsJsonObject();
        // 同名音频不拦：能走到这里说明 check() 已确认该 ID 当前没被任何谱面占用 ⇒ 已有的是删谱面后
        // 残留的孤儿文件（进回收站不会删音频），重导同 ID 直接覆盖它
        byte[] data = file.audioBytes();
        Path tmp = Files.createTempDirectory("rhythm-import-");
        Path input = tmp.resolve("input"), result = tmp.resolve("output.ogg");
        Path next = Files.createTempFile(assets, "sounds-", ".tmp");
        Path audioNext = null;
        try {
            if (!file.audio().toLowerCase(Locale.ROOT).endsWith(".ogg")) {
                Files.write(input, data);
                Process task = new ProcessBuilder(ffmpeg(game), "-nostdin", "-v", "error", "-protocol_whitelist",
                        "file", "-format_whitelist", "mp3,wav,flac,mov,ogg", "-i", input.toString(),
                        "-vn", "-c:a", "libvorbis", "-q:a", "7", result.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                if (!task.waitFor(180, TimeUnit.SECONDS)) {
                    task.destroyForcibly().waitFor();
                    throw new IOException("音频转换超时");
                }
                if (task.exitValue() != 0) throw new IOException("FFmpeg 转码失败");
                data = Files.readAllBytes(result);
            }
            int length = duration(data);
            var sound = new JsonObject();
            sound.addProperty("name", "rhythm_axe:" + id);
            sound.addProperty("stream", true);
            var array = new JsonArray();
            array.add(sound);
            var event = new JsonObject();
            event.add("sounds", array);
            sounds.add("rhythm_axe." + id, event);
            Files.writeString(next, new GsonBuilder().setPrettyPrinting().create().toJson(sounds) + "\n");
            if (!Files.readString(config).equals(original)) throw new IOException("资源包刚被修改，请重试");
            Files.createDirectories(output.getParent());
            audioNext = Files.createTempFile(output.getParent(), "sounds-" + id + "-", ".ogg");
            Files.write(audioNext, data);
            Files.move(audioNext, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(next, config, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                // 配置没写成 ⇒ 别把 temp 里的 next 留下（finally 会删）；音频已被换成新内容，无碍
                throw e;
            }
            return length;
        } finally {
            Files.deleteIfExists(audioNext);
            Files.deleteIfExists(next);
            Files.deleteIfExists(input);
            Files.deleteIfExists(result);
            Files.deleteIfExists(tmp);
        }
    }
}
