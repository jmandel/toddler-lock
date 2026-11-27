package com.jmandel.toddlerlock.adb;

import java.math.BigInteger;
import java.security.SecureRandom;

/** Host-JVM checks of the curve and SPAKE2 code (no Android needed). */
public class Spake2Test {
    static int fails;
    static void check(String name, boolean ok) { System.out.println((ok ? "ok   " : "FAIL ") + name); if (!ok) fails++; }

    public static void main(String[] a) {
        // Values from the comment above BoringSSL's precomputed tables.
        check("M decodes to BoringSSL's x", Spake2.M.affineX().equals(new BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232")));
        check("M decodes to BoringSSL's y", Spake2.M.affineY().equals(new BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114")));
        check("N decodes to BoringSSL's x", Spake2.N.affineX().equals(new BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424")));
        check("base point has order L", Edwards.BASE.times(Edwards.L).encode()[0] == 1 && Edwards.BASE.times(Edwards.L).affineX().signum() == 0);
        check("encode/decode round trip", Bytes.hex(Edwards.decode(Spake2.M.encode()).encode()).equals("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"));
        // RFC 8032 test 1 public key: secret scalar from SHA-512 of the seed, clamped.
        byte[] seed = Bytes.hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        byte[] h = Spake2.sha512(seed);
        h[0] &= (byte) 248; h[31] &= 127; h[31] |= 64;
        byte[] s = java.util.Arrays.copyOf(h, 32);
        check("RFC 8032 public key", Bytes.hex(Edwards.BASE.times(Bytes.fromLittleEndian(s)).encode())
            .equals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"));
        check("M has a small-order component (so the password-scalar fix-up matters)",
            Spake2.M.times(Edwards.L).affineX().signum() != 0 || !Spake2.M.times(Edwards.L).affineY().equals(BigInteger.ONE));

        SecureRandom r = new SecureRandom();
        byte[] client = "adb pair client\0".getBytes(), server = "adb pair server\0".getBytes();
        for (int i = 0; i < 5; i++) {
            byte[] pw = ("12345" + i).getBytes();
            Spake2 alice = new Spake2(true, client, server, pw, r), bob = new Spake2(false, server, client, pw, r);
            check("same password -> same key (" + i + ")", java.util.Arrays.equals(alice.finish(bob.message), bob.finish(alice.message)));
        }
        Spake2 alice = new Spake2(true, client, server, "111111".getBytes(), r), bob = new Spake2(false, server, client, "111112".getBytes(), r);
        check("different password -> different key", !java.util.Arrays.equals(alice.finish(bob.message), bob.finish(alice.message)));
        System.exit(fails == 0 ? 0 : 1);
    }
}
