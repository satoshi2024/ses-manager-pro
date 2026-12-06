package com.ses.migrator;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 名前の集合。名前そのものではなく 128 bit の hash だけを持つ（数百万件でも memory を使い切らない。1件 16 byte と空き）。
 */
final class NameSet {

    private static final int INITIAL = 1 << 12;

    private long[] slots = new long[INITIAL * 2];
    private int size;

    /** @return 新しい名前か */
    boolean add(String name) {
        if ((size + 1) * 3L > slots.length) {
            grow();
        }
        long[] hash = hash(name);
        if (!insert(slots, hash[0], hash[1])) {
            return false;
        }
        size++;
        return true;
    }

    boolean contains(String name) {
        long[] hash = hash(name);
        int mask = slots.length / 2 - 1;
        for (int index = (int) hash[1] & mask; ; index = index + 1 & mask) {
            long high = slots[index * 2];
            long low = slots[index * 2 + 1];
            if (high == 0 && low == 0) {
                return false;
            }
            if (high == hash[0] && low == hash[1]) {
                return true;
            }
        }
    }

    int size() {
        return size;
    }

    private void grow() {
        long[] larger = new long[Math.multiplyExact(slots.length, 2)];
        for (int index = 0; index < slots.length; index += 2) {
            if (slots[index] != 0 || slots[index + 1] != 0) {
                insert(larger, slots[index], slots[index + 1]);
            }
        }
        slots = larger;
    }

    private static boolean insert(long[] slots, long high, long low) {
        int mask = slots.length / 2 - 1;
        for (int index = (int) low & mask; ; index = index + 1 & mask) {
            if (slots[index * 2] == 0 && slots[index * 2 + 1] == 0) {
                slots[index * 2] = high;
                slots[index * 2 + 1] = low;
                return true;
            }
            if (slots[index * 2] == high && slots[index * 2 + 1] == low) {
                return false;
            }
        }
    }

    private static long[] hash(String name) {
        ByteBuffer buffer = ByteBuffer.wrap(sha256(name.getBytes(StandardCharsets.UTF_8)));
        long high = buffer.getLong();
        long low = buffer.getLong();
        // 空きの印（0・0）と区別する
        return new long[]{high == 0 && low == 0 ? 1 : high, low};
    }

    /** 証拠に出す名前の hash（先頭の 16 桁）。 */
    static String shortHash(String name) {
        return HexFormat.of().formatHex(sha256(name.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
