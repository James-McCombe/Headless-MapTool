// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.gamedata.data.DataValueFactory;
import net.rptools.maptool.model.library.Library;
import net.rptools.parser.ParserException;

/** Bounded, required property effects for one owned offline initialization. */
final class OfflineBulkInitialization {
    enum Category { CREATE, UPDATE }
    record Resource(String phase, String path, int bytes, String sha256) {}
    record Read(String phase, String property) {}
    record Write(String phase, String property, Category category, DataType type) {}
    record OrderedWrite(Write effect, String inputSha256) {
        OrderedWrite {
            if (!inputSha256.matches("[a-fA-F0-9]{64}"))
                throw new IllegalArgumentException("Expected an exact ordered write input digest");
        }
    }

    record Plan(Set<Resource> resources, Set<Read> reads, Set<Write> writes, List<OrderedWrite> orderedWrites,
                long maxResourceBytes, long maxWriteBytes, int maxValueBytes, int maxWrites,
                List<Resource> readOrder) {
        Plan(Set<Resource> resources, Set<Read> reads, Set<Write> writes,
             long maxResourceBytes, long maxWriteBytes, int maxValueBytes, int maxWrites) {
            this(resources, reads, writes, List.of(), maxResourceBytes, maxWriteBytes, maxValueBytes, maxWrites, List.of());
        }

        Plan(Set<Resource> resources, Set<Read> reads, List<OrderedWrite> orderedWrites,
             long maxResourceBytes, long maxWriteBytes, int maxValueBytes, int maxWrites) {
            this(resources, reads, Set.of(), orderedWrites, maxResourceBytes, maxWriteBytes, maxValueBytes, maxWrites, List.of());
        }

        Plan {
            resources = Set.copyOf(resources);
            reads = Set.copyOf(reads);
            writes = Set.copyOf(writes);
            orderedWrites = List.copyOf(orderedWrites);
            readOrder = List.copyOf(readOrder);
            if (!readOrder.isEmpty() && (readOrder.size() != resources.size()
                    || !Set.copyOf(readOrder).equals(resources)))
                throw new IllegalArgumentException("Invalid offline bulk resource order");
            if (resources.isEmpty() || writes.isEmpty() == orderedWrites.isEmpty()
                    || maxResourceBytes <= 0 || maxWriteBytes <= 0
                    || maxValueBytes <= 0 || maxWrites <= 0
                    || resources.stream().map(r -> new Read(r.phase(), r.path())).distinct().count() != resources.size()
                    || writes.stream().map(w -> new Read(w.phase(), w.property())).distinct().count() != writes.size()
                    || writes.stream().anyMatch(Plan::invalidEffect)
                    || orderedWrites.stream().map(OrderedWrite::effect).anyMatch(Plan::invalidEffect))
                throw new IllegalArgumentException("Invalid offline bulk initialization plan");
        }

        private static boolean invalidEffect(Write effect) {
            return effect.phase().isBlank() || effect.property().isBlank() || effect.property().startsWith("internal:")
                    || effect.type() == DataType.ASSET || effect.type() == DataType.UNDEFINED;
        }
    }

    record Progress(int resources, long resourceBytes, int writes, long writeBytes) {}
    private final OfflineLibraryActivation owner;
    private final Plan plan;
    private final Set<Resource> read = new HashSet<>();
    private final Set<Write> written = new HashSet<>();
    private ParserException denial;
    private int orderedIndex;
    private long resourceBytes;
    private long writeBytes;

    OfflineBulkInitialization(OfflineLibraryActivation owner, Plan plan) {
        this.owner = owner;
        this.plan = plan;
    }

    Resource authorizeResource(String path) throws ParserException {
        var resource = plan.resources().stream()
                .filter(r -> r.phase().equals(owner.snapshot().phase()) && r.path().equals(path))
                .findFirst().orElseThrow(() -> deny("unapproved resource"));
        if (read.contains(resource)) throw deny("repeated resource");
        if (!plan.readOrder().isEmpty() && !plan.readOrder().get(read.size()).equals(resource))
            throw deny("unexpected ordered resource");
        if (resource.bytes() <= 0 || resource.bytes() > plan.maxResourceBytes() - resourceBytes)
            throw deny("resource byte budget exceeded");
        return resource;
    }

    void acceptResource(Resource resource, DataValue value) throws ParserException {
        if (value.getDataType() != DataType.ASSET) throw deny("unexpected resource type");
        var bytes = value.asAsset().getData();
        if (bytes.length != resource.bytes() || !digest(bytes).equalsIgnoreCase(resource.sha256()))
            throw deny("resource identity mismatch");
        read.add(resource);
        resourceBytes += bytes.length;
    }

    void authorizeRead(Library library, String property) throws ParserException {
        requireOwner(library);
        if (!plan.reads().contains(new Read(owner.snapshot().phase(), property)))
            throw deny("unapproved property read");
    }

    void write(Library library, String property, Object value) throws ParserException {
        requireOwner(library);
        var ordered = nextOrderedWrite(property);
        var rule = ordered == null ? unorderedWrite(property) : ordered.effect();
        if (writeCount() >= plan.maxWrites()) throw deny("write count exceeded");
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof JsonObject || value instanceof JsonArray))
            throw deny("unsupported property input");
        String text = value.toString();
        if (text.length() > plan.maxValueBytes() || text.length() > plan.maxWriteBytes() - writeBytes)
            throw deny("property input byte budget exceeded");
        byte[] input = text.getBytes(StandardCharsets.UTF_8);
        if (input.length > plan.maxValueBytes() || input.length > plan.maxWriteBytes() - writeBytes)
            throw deny("property input byte budget exceeded");

        var nativeValue = value instanceof JsonArray array ? DataValueFactory.fromJsonArray(property, array)
                : NativeExecution.parseScriptDataValue(property, value);
        if (nativeValue.getDataType() != rule.type()) throw deny("unexpected converted property type");
        if (ordered != null && !digest(input).equalsIgnoreCase(ordered.inputSha256()))
            throw deny("ordered property input mismatch");
        String namespace = owner.callbackLibrary().getNamespace().join().toLowerCase(Locale.ROOT);
        var previous = await(owner.datastore().getProperty("addon:", namespace, property));
        if (previous.isUndefined() != (rule.category() == Category.CREATE))
            throw deny("property create/update mismatch");
        var data = await(library.getLibraryData());
        owner.callbackLibrary();
        await(data.setData(nativeValue));
        if (ordered == null) written.add(rule);
        else orderedIndex++;
        writeBytes += input.length;
    }

    private OrderedWrite nextOrderedWrite(String property) throws ParserException {
        if (plan.orderedWrites().isEmpty()) return null;
        if (orderedIndex == plan.orderedWrites().size()) throw deny("ordered property writes already complete");
        var next = plan.orderedWrites().get(orderedIndex);
        if (!next.effect().phase().equals(owner.snapshot().phase()) || !next.effect().property().equals(property))
            throw deny("unexpected ordered property or phase");
        return next;
    }

    private Write unorderedWrite(String property) throws ParserException {
        var rule = plan.writes().stream()
                .filter(w -> w.phase().equals(owner.snapshot().phase()) && w.property().equals(property))
                .findFirst().orElseThrow(() -> deny("unapproved property write"));
        if (written.contains(rule)) throw deny("repeated property write");
        return rule;
    }

    private int writeCount() { return written.size() + orderedIndex; }

    ParserException denial() { return denial; }

    void requireComplete() throws ParserException {
        if (read.size() != plan.resources().size() || writeCount() != plan.writes().size() + plan.orderedWrites().size())
            throw deny("required initialization effects are incomplete");
    }

    Progress progress() { return new Progress(read.size(), resourceBytes, writeCount(), writeBytes); }

    private void requireOwner(Library library) throws ParserException {
        if (owner.callbackLibrary() != library) throw deny("foreign datastore");
        owner.requireNoCallbackFailure();
    }

    private <T> T await(CompletableFuture<T> future) throws ParserException {
        try {
            return future.get(owner.scopedScripts().remainingNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            owner.recordCallbackFailure(error);
            throw new ParserException(error);
        } catch (TimeoutException | ExecutionException error) {
            owner.recordCallbackFailure(error);
            throw new ParserException(error);
        }
    }

    private ParserException deny(String effect) {
        var failure = new ParserException("Offline bulk initialization: " + effect);
        if (denial == null) denial = failure;
        owner.recordCallbackFailure(failure);
        return failure;
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
