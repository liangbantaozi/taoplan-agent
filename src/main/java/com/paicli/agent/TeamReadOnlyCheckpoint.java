package com.paicli.agent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.review.ReviewPathPolicy;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Local, authenticated storage for the opt-in Team read-only execution path. */
final class TeamReadOnlyCheckpoint {
    private static final int VERSION = 1;
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SOURCE_BYTES = 16 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final SecureRandom RANDOM = new SecureRandom();

    record Identity(String root, String provider, String model, int window,
                    boolean tools, String clientType, String authorization, String task) {}
    record State(int version, int batch, Identity identity, Map<String, String> sourceHashes,
                 TeamRunBudget.Checkpoint budget, List<AgentOrchestrator.ExecutionStep> steps) {
        State(int batch, Identity identity, Map<String, String> sourceHashes,
              TeamRunBudget.Checkpoint budget, List<AgentOrchestrator.ExecutionStep> steps) {
            this(VERSION, batch, identity, sourceHashes, budget, List.copyOf(steps));
        }
    }

    private final Path directory;
    private final SecretKey key;

    TeamReadOnlyCheckpoint(Path directory, Path root, SecretKey key) throws IOException {
        this.directory = directory.toRealPath();
        if (!this.directory.equals(directory.toAbsolutePath().normalize())
                || !Files.isDirectory(this.directory) || this.directory.startsWith(root)
                || root.startsWith(this.directory) || key == null || !"AES".equalsIgnoreCase(key.getAlgorithm())) {
            throw new IOException("检查点需要独立的本地目录及 AES 密钥");
        }
        this.key = key;
    }

    static Map<String, String> fingerprint(Path root, Set<Path> files) throws IOException {
        if (files.size() > 64) throw new IOException("只读检查点最多绑定 64 个文件");
        Map<String, String> hashes = new LinkedHashMap<>();
        for (Path file : files.stream().sorted().toList()) {
            Path relative = file.normalize();
            if (file.isAbsolute() || !relative.equals(file) || file.startsWith("..")) {
                throw new IOException("检查点文件必须为项目内的相对路径");
            }
            Path target = ReviewPathPolicy.resolveEntry(root, root.resolve(file));
            if (!root.resolve(file).equals(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("检查点文件不可访问");
            }
            hashes.put(file.toString(), digest(readBounded(target, MAX_SOURCE_BYTES)));
        }
        return Map.copyOf(hashes);
    }

    private static String digest(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (GeneralSecurityException e) {
            throw new IOException("无法核验检查点文件", e);
        }
    }

    State load(int batch) throws IOException {
        Path path = file(batch, ".checkpoint");
        byte[] encoded = readBounded(path, MAX_FILE_BYTES);
        if (encoded.length < 28) throw new IOException("检查点无效");
        byte[] nonce = Arrays.copyOf(encoded, 12);
        State state = JSON.readValue(crypt(Cipher.DECRYPT_MODE, batch, nonce,
                Arrays.copyOfRange(encoded, 12, encoded.length)), State.class);
        if (state.version() != VERSION || state.batch() != batch) throw new IOException("检查点版本或批次不符");
        return state;
    }

    void claim(int batch) throws IOException {
        // A durable one-time claim prevents replay after a crash or concurrent resume.
        create(file(batch, ".claimed"), new byte[] {1});
    }

    void save(State state) throws IOException {
        byte[] json = JSON.writeValueAsBytes(state);
        if (json.length > MAX_FILE_BYTES - 28) throw new IOException("检查点超出大小限制");
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, state.batch(), nonce, json);
        create(file(state.batch(), ".checkpoint"),
                ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
    }

    private Path file(int batch, String suffix) {
        return directory.resolve("batch-" + batch + suffix);
    }

    private byte[] crypt(int mode, int batch, byte[] nonce, byte[] bytes) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(("TaoPlan Team " + VERSION + " / " + batch + " / " + directory)
                    .getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException e) {
            throw new IOException("检查点身份验证失败", e);
        }
    }

    private static byte[] readBounded(Path path, int limit) throws IOException {
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("检查点输入超出大小限制");
            return bytes;
        }
    }

    private static void create(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }
}