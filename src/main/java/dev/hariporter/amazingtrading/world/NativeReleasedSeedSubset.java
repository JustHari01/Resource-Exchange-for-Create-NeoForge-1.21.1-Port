/*
 * SPDX-License-Identifier: MIT
 * Limited semantic translation from the exact rights-checked upstream 0.1.9 mapping.
 */
package dev.hariporter.amazingtrading.world;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Seed;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Not wired to a live resource reload. Uses one exact review index, not arbitrary remote configs. */
public final class NativeReleasedSeedSubset {
    private static final int MAX_INDEX=160_000;
    private static final String EXACT_SHA="ca8a2281604f691238ab895ca7197ea6b4465de4b6207b373db758a8a5da4dd3";
    private static final String SOURCE_COMMIT="4406192e6da2100e917f03aee56b3b0d4dff9a15";
    private static final Pattern LEGACY_HORN=Pattern.compile("minecraft:goat_horn\\{instrument:\"(minecraft:[a-z_]+_goat_horn)\"\\}");

    public record Snapshot(List<Seed> base,Map<StockKey,BigInteger> exactComponents,
                           List<String> unavailable,int unmappedTags,int unmodeledConversions) {
        public Snapshot {base=List.copyOf(base);exactComponents=Map.copyOf(exactComponents);unavailable=List.copyOf(unavailable);}
    }

    public static Snapshot validate(MinecraftServer server,InputStream reviewIndex) throws IOException {
        if(!server.isSameThread())throw new IllegalStateException("Read version-specific registries only on the server tick");
        byte[] bytes=Objects.requireNonNull(reviewIndex).readNBytes(MAX_INDEX+1);
        if(bytes.length>MAX_INDEX||!sha(bytes).equals(EXACT_SHA))throw new IOException("Invalid pinned base data hash or size");
        JsonObject doc=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
        if(!SOURCE_COMMIT.equals(doc.get("source_commit").getAsString()))throw new IOException("Invalid pinned source provenance");
        List<String> missing=new ArrayList<>();
        List<Seed> base=new ArrayList<>();
        for(var e:doc.getAsJsonObject("direct_positive_base_seeds").entrySet()) {
            var id=ResourceLocation.parse(e.getKey());
            if(BuiltInRegistries.ITEM.containsKey(id) && !id.equals(BuiltInRegistries.ITEM.getKey(Items.AIR))) {
                base.add(new Seed(id.toString(),positive(e.getValue())));
            } else {
                missing.add(e.getKey());
            }
        }
        Map<StockKey,BigInteger> exact=new HashMap<>();
        JsonObject held=doc.getAsJsonObject("withheld_keys_and_values");
        for(var e:held.getAsJsonObject("other").entrySet()) {
            var m=LEGACY_HORN.matcher(e.getKey());
            if(!m.matches()||e.getValue().getAsJsonArray().size()!=1){missing.add(e.getKey());continue;}
            var id=ResourceLocation.parse(m.group(1));
            var holder=server.registryAccess().registryOrThrow(Registries.INSTRUMENT).getHolder(ResourceKey.create(Registries.INSTRUMENT,id));
            if(holder.isEmpty()){missing.add(e.getKey());continue;}
            ItemStack variant=new ItemStack(Items.GOAT_HORN);
            variant.set(DataComponents.INSTRUMENT,holder.get());
            StockKey key=TradeWorldData.canonicalKey(variant,server.registryAccess());
            BigInteger n=positive(e.getValue().getAsJsonArray().get(0).getAsJsonObject().get("values_before"));
            if(exact.putIfAbsent(key,n)!=null)throw new IOException("Two legacy instrument variants resolved to the same native key");
        }
        JsonObject originalFiles=doc.getAsJsonObject("pinned_files");
        int conversions=originalFiles.entrySet().stream().mapToInt(e->e.getValue().getAsJsonObject().get("conversion_count").getAsInt()).sum();
        return new Snapshot(base,exact,missing,held.getAsJsonObject("legacy_tags").size(),conversions);
    }

    private static BigInteger positive(JsonElement e) throws IOException {
        String raw=e.getAsString();
        if(!raw.matches("[1-9][0-9]{0,9}"))throw new IOException("A pinned seed is not a canonical positive point amount");
        return new BigInteger(raw);
    }

    private static String sha(byte[] bytes) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException unsupported){throw new IllegalStateException(unsupported);}
    }
}
