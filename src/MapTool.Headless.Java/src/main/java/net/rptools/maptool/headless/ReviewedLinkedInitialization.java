// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** Exact synthetic sources admitted to detached callback qualification. */
enum ReviewedLinkedInitialization {
    FIRST_ONLY("org.headless.linkedinit", Map.of("onFirstInit", "start"), Map.of(
            "library.json", Set.of("b253f8a8af8b2e0cbd938fdafb3d2829de300d3f56f92d195c7b19faf0aff0b7"),
            "events.json", Set.of("e0287452be5f15d49a5f986f15d71915e2c5e6fcd513b0af76711c172e6f99fe"),
            "library/mtscript/public/start.mts",
            Set.of("5f6ddce3af9a5b474adc11254c2c762dbd1d959aa76ab9e3db5501ef90b03026"),
            "library/public/calculate.js",
            Set.of("c7b91c5f976147c2cecc0315df0b875a560a764c2de2d70571e326f61868e7d2",
                    "b295274c03225bde2f9e764046be9945b42e58d3b88df34cb75deafa68d186a2")),
            "reviewed-linked-failure"),
    REPEATED("org.headless.repeatedinit", Map.of("onFirstInit", "first", "onInit", "init"), Map.of(
            "library.json", Set.of("86a6f87f5367f05b307380782e4b55a0bc39423ac9a563ff447751312a52a4c1"),
            "events.json", Set.of("2986e2659429f2dfa91bd6554f2ba0301ff0b2b1e2388b8f023698eca019d051"),
            "library/mtscript/public/first.mts",
            Set.of("1d080b9ea8c9327dee3726fd0b44bce3d4627575f5015a1ee1abd55ea1069827"),
            "library/mtscript/public/init.mts",
            Set.of("7fcaaa856b918510df07c35e02a3af76f3a2604e4555a2eb7b3572b7ba447395"),
            "library/public/calculate.js",
            Set.of("16423f618deda5bfb69632cdb49a6e2f34ee97748544e75d688a3f8f1c07e8ca",
                    "c13774dbaee5046bfbd7d078416553d84c2da8a09ca5fb2e64117b4fd92432ab")),
            "reviewed-on-init-failure"),
    DIRECT_JS("org.headless.jsinit", Map.of("onFirstInit", "first", "onInit", "init"), Map.of(
            "library.json", Set.of("06be69a015a2a048df4e0fe3b00cf9f356e49e7f94e5f34043aea20bb4d03fe5"),
            "events.json", Set.of("fd2f6b3d1755bff8f82a2737d50f4045d6ef1473c78300d29429ffd87c1031c3"),
            "library/mtscript/public/first.mts",
            Set.of("4075fb3370e2ca3d0ebb0ea3f132e39179000218b3a3883caf05857712328972"),
            "library/mtscript/public/init.mts",
            Set.of("91f5bdc0fc5873382b4a2c7a90f583f4667b9068791b0ebf1b6ce8c16259ceb9"),
            "library/public/init.js",
            Set.of("795c1ff7443b3d3a577592d370aaa766bea1f397012b10ccac4c223e1e7e52c7",
                    "da6f5ef1f341daac3ab6d7a9d8ac6f5a42b301eba543422f407a6d4b0162e7ed")),
            "reviewed-js-init-failure"),
    DIRECT_JS_FIRST("org.headless.jsfirstinit", Map.of("onFirstInit", "first", "onInit", "init"), Map.of(
            "library.json", Set.of("814766b0b004dbdab54327859654b0e73dfb4d08cc8930680ccac957545c66e5"),
            "events.json", Set.of("3826339c6718ee04a676dc4247523b99b2f700dfc47970e091cb59d4b4fff0a5"),
            "library/mtscript/public/first.mts",
            Set.of("1be83c18f9a7e6be73bb40351b5096e45b7c1c6dc79030332d1afd20737d6daa"),
            "library/mtscript/public/init.mts",
            Set.of("5cb9579ab2b16c3844e3a01d88f27961834aedaa2b80fe3573d83671546371ac"),
            "library/public/init.js",
            Set.of("9c04b7249b026ab2679508bea9bf3b31e54f0950ff979989ae4a19fd6d1ded8d",
                    "1a0ae7b8cd0bdd72cf95162f465e7be61869bee22f0341393e3d988dbb2bec94")),
            "reviewed-js-first-init-failure"),
    PARTIAL_INIT("org.headless.jspartialinit", Map.of("onFirstInit", "first", "onInit", "init"), Map.of(
            "library.json", Set.of("648754a8e1d85d7319446a2498b4977bfb14aabf399a474fbf516fbd92e783af"),
            "events.json", Set.of("3826339c6718ee04a676dc4247523b99b2f700dfc47970e091cb59d4b4fff0a5"),
            "library/mtscript/public/first.mts",
            Set.of("4d9d9c7b883989797aecfb126d2debc306ab619d197a6cc656adf7797e23b43d"),
            "library/mtscript/public/init.mts",
            Set.of("4ce02ef4a3a8ddc279078d7f15a9c12153d69e0f17b0c9ada62653e0b5f6581e"),
            "library/public/init.js",
            Set.of("789779ee9a9da850fac2b3712d7c71ef8993aec4e6fbe582c438ff4fb9d03563")),
            "reviewed-partial-init-failure"),
    PARTIAL_FIRST_INIT("org.headless.jspartialfirstinit", Map.of("onFirstInit", "first", "onInit", "init"), Map.of(
            "library.json", Set.of("bb105396d3c90612cbf8355e4225f2cdbed4ede4e31579aa6704fa320063bcb0"),
            "events.json", Set.of("3826339c6718ee04a676dc4247523b99b2f700dfc47970e091cb59d4b4fff0a5"),
            "library/mtscript/public/first.mts",
            Set.of("0cd429f6f7b019b46d49d377318a5feb7f34e1384cae9c1307f903985db2d718"),
            "library/mtscript/public/init.mts",
            Set.of("f6c0ecb96455e9fc51f2ddc3c58982defc675a66475d11e4bc496bc50d4bcc83"),
            "library/public/init.js",
            Set.of("bdd0f9bd4435bd318bf52ab1d5b4d1135600003447fa5c7d4c5d2b3a5583c564")),
            "reviewed-partial-first-init-failure");

    static final String JS_HANDLER = "public/init.js";

    private final String namespace;
    final Map<String, String> callbacks;
    private final Map<String, Set<String>> entries;
    final String failureMarker;

    ReviewedLinkedInitialization(String namespace, Map<String, String> callbacks,
                                 Map<String, Set<String>> entries, String failureMarker) {
        this.namespace = namespace;
        this.callbacks = callbacks;
        this.entries = entries;
        this.failureMarker = failureMarker;
    }

    static ReviewedLinkedInitialization select(String namespace, String version) {
        if (!"1.0.0".equals(version)) return null;
        for (var profile : values()) {
            if (profile.namespace.equals(namespace)) return profile;
        }
        return null;
    }

    Map<String, String> javascriptEvents() {
        return switch (this) {
            case DIRECT_JS -> Map.of("onInit", JS_HANDLER);
            case DIRECT_JS_FIRST, PARTIAL_INIT, PARTIAL_FIRST_INIT -> Map.of("onFirstInit", JS_HANDLER, "onInit", JS_HANDLER);
            default -> Map.of();
        };
    }

    Set<String> paths() { return entries.keySet(); }

    void verifyEntry(String path, byte[] source) throws IOException {
        try {
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
            if (!entries.getOrDefault(path, Set.of()).contains(digest))
                throw new IOException("Reviewed linked initialization entry differs: " + path);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    void verifyResource(byte[] source) throws IOException {
        verifyEntry("library/public/calculate.js", source);
    }
}
