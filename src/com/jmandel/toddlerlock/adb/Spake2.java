package com.jmandel.toddlerlock.adb;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * SPAKE2 over edwards25519 as BoringSSL implements it (crypto/curve25519/
 * spake25519), which is what adbd uses for Wireless debugging pairing. The
 * parts that differ from a textbook SPAKE2 and must match exactly:
 *  - the private scalar is (random mod L)·8, so the peer's small-order
 *    components drop out of the shared point;
 *  - the password scalar is SHA-512(password) mod L, then L, 2L and 4L are
 *    added according to its low bits so it becomes a multiple of 8 (BoringSSL's
 *    fix for an early bug; M and N have small-order parts, so this changes
 *    the mask point and has to be reproduced);
 *  - the key is SHA-512 over length-prefixed (8-byte little-endian) fields:
 *    Alice's name, Bob's name, Alice's message, Bob's message, the shared
 *    point, and the full SHA-512 of the password.
 */
final class Spake2 {
    /** BoringSSL's fixed points, generated from "edwards25519 point generation seed (M|N)". */
    static final Edwards M = Edwards.decode(Bytes.hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"));
    static final Edwards N = Edwards.decode(Bytes.hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"));

    private final boolean alice;
    private final byte[] myName, theirName;
    private final BigInteger privateScalar, passwordScalar;
    private final byte[] passwordHash;
    final byte[] message;

    /** alice: the client in adb pairing; names are adb's "adb pair client\0" / "adb pair server\0". */
    Spake2(boolean alice, byte[] myName, byte[] theirName, byte[] password, SecureRandom random) {
        this.alice = alice;
        this.myName = myName;
        this.theirName = theirName;
        byte[] r = new byte[64];
        random.nextBytes(r);
        privateScalar = Bytes.fromLittleEndian(r).mod(Edwards.L).shiftLeft(3);
        passwordHash = sha512(password);
        BigInteger w = Bytes.fromLittleEndian(passwordHash).mod(Edwards.L);
        for (int bit = 0; bit < 3; bit++)
            if (w.testBit(bit)) w = w.add(Edwards.L.shiftLeft(bit));
        passwordScalar = w;
        Edwards mask = (alice ? M : N).times(passwordScalar);
        message = Edwards.BASE.times(privateScalar).add(mask).encode();
    }

    /** The shared 64-byte key, or null if their message is not a curve point. */
    byte[] finish(byte[] theirMessage) {
        Edwards qStar = Edwards.decode(theirMessage);
        if (qStar == null) return null;
        Edwards q = qStar.subtract((alice ? N : M).times(passwordScalar));
        byte[] shared = q.times(privateScalar).encode();
        ByteArrayOutputStream t = new ByteArrayOutputStream();
        if (alice) {
            field(t, myName); field(t, theirName); field(t, message); field(t, theirMessage);
        } else {
            field(t, theirName); field(t, myName); field(t, theirMessage); field(t, message);
        }
        field(t, shared);
        field(t, passwordHash);
        return sha512(t.toByteArray());
    }

    private static void field(ByteArrayOutputStream out, byte[] data) {
        long n = data.length;
        for (int i = 0; i < 8; i++) { out.write((int) (n & 0xff)); n >>= 8; }
        out.write(data, 0, data.length);
    }

    static byte[] sha512(byte[] in) {
        try { return MessageDigest.getInstance("SHA-512").digest(in); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
