/*
 * SPDX-License-Identifier: MIT
 * Unofficial source draft for Create: Amazing Trading (Robocraft999).
 * Native save adapter authored for Minecraft 1.21.1; do not claim migration yet.
 */
package dev.hariporter.amazingtrading.world;

import dev.hariporter.amazingtrading.ledger.TradeLedger.Account;
import dev.hariporter.amazingtrading.ledger.TradeLedger.StockKey;
import dev.hariporter.amazingtrading.ledger.TradeMarketBook;
import dev.hariporter.amazingtrading.ledger.TradeMarketBook.Snapshot;
import java.io.ByteArrayOutputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * An independent save namespace; no automatic migration from legacy Forge.
 * Individual wallets follow the owner; shop stock is shared within each dimension.
 * Keep both in one overworld record so the bank snapshot cannot persist only one half.
 * Durability relative to region and player files is separate and requires real restart tests.
 */
public final class TradeWorldData extends SavedData {
    private static final String LOCATION="amazingtrading_neo_port_market_p1";
    private static final int SCHEMA=2; // owner-stock prototype was never run or installed
    private static final Factory<TradeWorldData> FACTORY=new Factory<>(TradeWorldData::new,TradeWorldData::load);
    private TradeMarketBook book=TradeMarketBook.empty();
    private final Map<String,Map<StockKey,ItemStack>> prototypes=new HashMap<>();
    private CompoundTag quarantine;
    private String quarantineReason="";

    private TradeWorldData() {}

    public static TradeWorldData get(ServerLevel level) {
        requireServerThread(level);
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY,LOCATION);
    }

    public Snapshot snapshot(ServerLevel level,UUID owner) {
        requireUsable(level);
        return book.snapshot(dimension(level),owner);
    }

    public ItemStack copyPrototype(ServerLevel level,StockKey key) {
        requireUsable(level);
        ItemStack s=prototypes.getOrDefault(dimension(level),Map.of()).get(Objects.requireNonNull(key));
        return s==null?ItemStack.EMPTY:s.copy();
    }

    public boolean quarantined(){return quarantine!=null;}
    public String quarantineReason(){return quarantineReason;}

    /** Only the server's slot mutation adapter supplies a verified transaction result. */
    boolean persistVerifiedNext(ServerLevel level,Snapshot expected,Account next,
                                StockKey newKey,ItemStack candidatePrototype) {
        requireUsable(level);
        String market=dimension(level);
        if(!market.equals(expected.dimension()))return false;
        var proposed=book.commit(expected,next);
        if(proposed.isEmpty())return false;
        Map<StockKey,ItemStack> fresh=new HashMap<>(prototypes.getOrDefault(market,Map.of()));
        var registries=level.registryAccess();
        if(newKey!=null && next.stock().containsKey(newKey)) {
            ItemStack current=fresh.get(newKey);
            if(candidatePrototype==null || candidatePrototype.isEmpty()
                    || !newKey.equals(canonicalKey(candidatePrototype,registries))) return false;
            if(current==null) fresh.put(newKey,candidatePrototype.copyWithCount(1));
            else if(!ItemStack.isSameItemSameComponents(current,candidatePrototype)) return false;
        }
        fresh.keySet().retainAll(next.stock().keySet());
        if(!fresh.keySet().equals(next.stock().keySet())) return false;
        Map<StockKey,ItemStack> immutable=Map.copyOf(fresh);
        if(immutable.isEmpty())prototypes.remove(market);else prototypes.put(market,immutable);
        book=proposed.get();
        setDirty();
        return true;
    }

    /** Item identity includes the native component patch, excluding stack count. */
    public static StockKey canonicalKey(ItemStack stack,HolderLookup.Provider registries) {
        if(stack.isEmpty())throw new IllegalArgumentException("No prototype for empty item");
        Tag payload=stack.copyWithCount(1).save(registries);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream data=new DataOutputStream(bytes)) {
            canonicalNbt(payload,data);
        } catch(IOException e){throw new IllegalStateException("Native item serialization failed",e);}
        try {
            var h=MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
            return new StockKey(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),HexFormat.of().formatHex(h));
        } catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    private static void canonicalNbt(Tag tag,DataOutput out) throws IOException {
        out.writeByte(tag.getId());
        if(tag instanceof CompoundTag compound) {
            String[] keys=compound.getAllKeys().stream().sorted().toArray(String[]::new);
            out.writeInt(keys.length);
            for(String key:keys) {
                out.writeUTF(key);
                canonicalNbt(Objects.requireNonNull(compound.get(key)),out);
            }
        } else if(tag instanceof ListTag list) {
            out.writeInt(list.size());
            for(Tag value:list)canonicalNbt(value,out);
        } else {
            tag.write(out);
        }
    }

    private static TradeWorldData load(CompoundTag persisted,HolderLookup.Provider registries) {
        TradeWorldData bank=new TradeWorldData();
        try {
            if(!persisted.contains("schema",Tag.TAG_INT) || persisted.getInt("schema")!=SCHEMA
                    || !persisted.contains("revision",Tag.TAG_LONG))throw new IllegalArgumentException("Unsupported bank schema");
            Map<UUID,BigInteger> wallets=new HashMap<>();
            for(Tag value:realList(persisted,"wallets",TradeMarketBook.MAX_WALLETS)) {
                CompoundTag row=(CompoundTag)value;
                String points=row.getString("points");
                if(!row.hasUUID("owner") || !row.contains("points",Tag.TAG_STRING)
                        ||points.length()>TradeMarketBook.MAX_POINTS_DIGITS || !points.matches("[1-9][0-9]*")
                        ||wallets.putIfAbsent(row.getUUID("owner"),new BigInteger(points))!=null)
                    throw new IllegalArgumentException("Missing or duplicate wallet");
            }
            Map<String,Map<StockKey,Long>> markets=new HashMap<>();
            for(Tag value:realList(persisted,"markets",TradeMarketBook.MAX_MARKETS)) {
                CompoundTag row=(CompoundTag)value;
                if(!row.contains("dimension",Tag.TAG_STRING))throw new IllegalArgumentException("Missing market dimension");
                String dimension=row.getString("dimension");
                Map<StockKey,Long> quantities=new HashMap<>();
                Map<StockKey,ItemStack> items=new HashMap<>();
                for(Tag it:realList(row,"stock",TradeMarketBook.MAX_VARIANTS)) {
                    CompoundTag entry=(CompoundTag)it;
                    if(!entry.contains("prototype",Tag.TAG_COMPOUND) || !entry.contains("quantity",Tag.TAG_LONG)
                            || !entry.contains("item",Tag.TAG_STRING) || !entry.contains("components",Tag.TAG_STRING))
                        throw new IllegalArgumentException("Incomplete stock entry");
                    ItemStack proto=ItemStack.parse(registries,entry.getCompound("prototype")).orElseThrow();
                    StockKey key=new StockKey(entry.getString("item"),entry.getString("components"));
                    if(proto.isEmpty()||proto.getCount()!=1||!key.equals(canonicalKey(proto,registries))
                            ||quantities.putIfAbsent(key,entry.getLong("quantity"))!=null)
                        throw new IllegalArgumentException("Duplicate or mismatching native prototype");
                    items.put(key,proto);
                }
                if(markets.putIfAbsent(dimension,Map.copyOf(quantities))!=null)
                    throw new IllegalArgumentException("Duplicate market dimension");
                bank.prototypes.put(dimension,Map.copyOf(items));
            }
            bank.book=TradeMarketBook.fromSaved(persisted.getLong("revision"),wallets,markets);
        } catch(RuntimeException invalid) {
            // Preserve the ENTIRE parsed payload and block facade writes. Minecraft's
            // outer data loader handles unreadable files before they get to this codec.
            bank.prototypes.clear();
            bank.quarantine=persisted.copy();
            bank.quarantineReason=invalid.getClass().getSimpleName();
        }
        return bank;
    }

    private static ListTag realList(CompoundTag tag,String key,int max) {
        Tag item=tag.get(key);
        if(!(item instanceof ListTag list) || list.size()>max
                || (!list.isEmpty() && list.getElementType()!=Tag.TAG_COMPOUND))
            throw new IllegalArgumentException("Unsupported "+key+" element type or count");
        return list;
    }

    @Override public CompoundTag save(CompoundTag destination,HolderLookup.Provider registries) {
        if(quarantine!=null)return quarantine.copy();
        destination.putInt("schema",SCHEMA);
        destination.putLong("revision",book.revision());
        ListTag wallets=new ListTag();
        book.wallets().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            CompoundTag row=new CompoundTag();
            row.putUUID("owner",entry.getKey());
            row.putString("points",entry.getValue().toString());
            wallets.add(row);
        });
        ListTag markets=new ListTag();
        book.markets().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            CompoundTag row=new CompoundTag();
            row.putString("dimension",entry.getKey());
            Map<StockKey,ItemStack> items=Objects.requireNonNull(prototypes.get(entry.getKey()));
            ListTag list=new ListTag();
            entry.getValue().entrySet().stream().sorted(Map.Entry.comparingByKey(
                    Comparator.comparing(StockKey::item).thenComparing(StockKey::componentsDigest))).forEach(stock -> {
                CompoundTag saved=new CompoundTag();
                saved.putString("item",stock.getKey().item());
                saved.putString("components",stock.getKey().componentsDigest());
                saved.putLong("quantity",stock.getValue());
                saved.put("prototype",Objects.requireNonNull(items.get(stock.getKey())).save(registries));
                list.add(saved);
            });
            row.put("stock",list);
            markets.add(row);
        });
        destination.put("wallets",wallets);
        destination.put("markets",markets);
        return destination;
    }

    private static String dimension(ServerLevel level){return level.dimension().location().toString();}

    private static void requireServerThread(ServerLevel level) {
        if(!level.getServer().isSameThread())throw new IllegalStateException("The bank belongs to the server tick thread");
    }

    private void requireUsable(ServerLevel level) {
        requireServerThread(level);
        if(quarantine!=null)throw new IllegalStateException("Read-only save quarantine; no accounts are replaced");
    }
}
