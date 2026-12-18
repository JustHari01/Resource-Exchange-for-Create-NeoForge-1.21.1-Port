/*
 * SPDX-License-Identifier: MIT
 * Unofficial experimental migration of Robocraft999's Create: Amazing Trading.
 * Source registration gate only; project packaging remains disabled.
 */
package dev.hariporter.amazingtrading.create;

import com.mojang.logging.LogUtils;
import com.simibubi.create.api.stress.BlockStressValues;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Rule;
import dev.hariporter.amazingtrading.world.NativeReleasedSeedSubset;
import dev.hariporter.amazingtrading.world.NativeVanillaValuationInput;
import dev.hariporter.amazingtrading.world.TradePriceBook;
import dev.hariporter.amazingtrading.world.TradeReloadCoordinator;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

@Mod(AmazingTradingNeoDraft.MOD_ID)
public final class AmazingTradingNeoDraft {
    public static final String MOD_ID="amazingtradingneo";
    private static final Logger LOGGER=LogUtils.getLogger();
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister.Items ITEMS=DeferredRegister.createItems(MOD_ID);
    private static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(Registries.MENU,MOD_ID);
    private static final DeferredHolder<MenuType<?>,MenuType<MarketShopMenu>> MARKET_MENU=MENUS.register("shop",
            ()->IMenuTypeExtension.create(MarketShopMenu::new));
    private static final DeferredRegister<BlockEntityType<?>> TYPES=DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE,MOD_ID);
    private static final DeferredBlock<KineticShredderBlock> SHREDDER=BLOCKS.registerBlock("create_shredder",
            props->new KineticShredderBlock(props,AmazingTradingNeoDraft::shredderType),
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3f,6f).requiresCorrectToolForDrops());
    private static final DeferredBlock<KineticShopBlock> SHOP=BLOCKS.registerBlock("shop",
            props->new KineticShopBlock(props,AmazingTradingNeoDraft::shopType,MarketShopMenu::open),
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(3f,6f).requiresCorrectToolForDrops());
    private static final DeferredHolder<BlockEntityType<?>,BlockEntityType<KineticShredderBlockEntity>> SHREDDER_TYPE=
            TYPES.register("create_shredder",()->BlockEntityType.Builder.of(
                    (pos,state)->new KineticShredderBlockEntity(shredderType(),pos,state,AmazingTradingNeoDraft::shredderSettings),
                    SHREDDER.get()).build(null));
    private static final DeferredHolder<BlockEntityType<?>,BlockEntityType<KineticShopBlock.Entity>> SHOP_TYPE=
            TYPES.register("shop",()->BlockEntityType.Builder.of(
                    (pos,state)->new KineticShopBlock.Entity(shopType(),pos,state),SHOP.get()).build(null));

    private static final Map<MinecraftServer,Services> SESSIONS=new HashMap<>();
    private record Services(TradePriceBook book,TradeReloadCoordinator reload,ExecutorService worker) {}

    public AmazingTradingNeoDraft(IEventBus modBus) {
        ITEMS.registerSimpleBlockItem(SHREDDER);
        ITEMS.registerSimpleBlockItem(SHOP);
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        TYPES.register(modBus);
        MENUS.register(modBus);
        modBus.addListener(MarketPackets::register);
        modBus.addListener(AmazingTradingNeoDraft::addCapability);
        modBus.addListener(AmazingTradingNeoDraft::setup);
        modBus.addListener(AmazingTradingNeoDraft::creativeTab);
        NeoForge.EVENT_BUS.addListener(AmazingTradingNeoDraft::serverStarted);
        NeoForge.EVENT_BUS.addListener(AmazingTradingNeoDraft::serverStopped);
        NeoForge.EVENT_BUS.addListener(AmazingTradingNeoDraft::datapackSync);
    }

    private static BlockEntityType<KineticShredderBlockEntity> shredderType(){return SHREDDER_TYPE.get();}
    private static BlockEntityType<KineticShopBlock.Entity> shopType(){return SHOP_TYPE.get();}

    private static void setup(FMLCommonSetupEvent event) {
        event.enqueueWork(()->{
            BlockStressValues.IMPACTS.register(SHREDDER.get(),()->16.0);
            BlockStressValues.IMPACTS.register(SHOP.get(),()->16.0);
        });
    }
    private static void addCapability(RegisterCapabilitiesEvent event) {
        KineticShredderBlockEntity.registerCapability(event,shredderType());
    }
    private static void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if(event.getTabKey()==CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(SHREDDER.get());
            event.accept(SHOP.get());
        }
    }

    static MenuType<MarketShopMenu> shopMenuType(){return MARKET_MENU.get();}
    static KineticShredderBlock fixtureShredderBlock(){return SHREDDER.get();}
    static KineticShopBlock fixtureShopBlock(){return SHOP.get();}
    static Optional<TradePriceBook> fixturePriceBook(ServerLevel level) {
        Services service=SESSIONS.get(level.getServer());
        return service==null?Optional.empty():Optional.of(service.book());
    }

    private static Optional<KineticShredderBlockEntity.Settings> shredderSettings(ServerLevel level) {
        Services service=SESSIONS.get(level.getServer());
        if(service==null||!service.book().ready())return Optional.empty();
        return Optional.of(new KineticShredderBlockEntity.Settings(200,16,Long.MAX_VALUE,service.book()));
    }
    private static Services newServices(MinecraftServer server) {
        var worker=Executors.newSingleThreadExecutor(r->{
            Thread t=new Thread(r,"AmazingTrading-Pricing");t.setDaemon(true);return t;
        });
        var book=new TradePriceBook(server);
        return new Services(book,new TradeReloadCoordinator(server,book,worker),worker);
    }

    private static void serverStarted(ServerStartedEvent event){refresh(event.getServer());}
    private static void datapackSync(OnDatapackSyncEvent event) {
        if(event.getPlayer()==null)refresh(event.getPlayerList().getServer());
    }
    private static void serverStopped(ServerStoppedEvent event) {
        var service=SESSIONS.remove(event.getServer());
        if(service!=null)service.worker().shutdownNow();
    }
    private static void refresh(MinecraftServer server) {
        if(!server.isSameThread()) {
            server.execute(()->refresh(server));
            return;
        }
        var service=SESSIONS.computeIfAbsent(server,AmazingTradingNeoDraft::newServices);
        service.reload().refresh(BigDecimal.valueOf(2),()->{
            var vanilla=NativeVanillaValuationInput.capture(server);
            var create=NativeCreateValuationInput.capture(server);
            try(var stream=AmazingTradingNeoDraft.class.getResourceAsStream("/amazingtradingneo/release-seed-index.json")) {
                if(stream==null)throw new IOException("Missing exact MIT-derived native seed review index");
                var seeds=NativeReleasedSeedSubset.validate(server,stream);
                ArrayList<Rule> all=new ArrayList<>(vanilla.supported());
                all.addAll(create.supported());
                Map<String,Integer> missing=new HashMap<>();
                vanilla.omitted().forEach((k,v)->missing.put("vanilla capture: "+k,v));
                create.omitted().forEach((k,v)->missing.put("Create capture: "+k,v));
                missing.put("legacy tags not yet mapped",seeds.unmappedTags());
                missing.put("legacy conversions not yet mapped",seeds.unmodeledConversions());
                missing.put("base/variant registry IDs unavailable",seeds.unavailable().size());
                return new TradeReloadCoordinator.Inputs(seeds.base(),all,seeds.exactComponents(),missing);
            }
        }).whenComplete((installed,error)->{
            if(error!=null)LOGGER.warn("Amazing Trading M1 pricing unavailable; no item will be charged or shredded",error);
            else LOGGER.info("Amazing Trading M1 recipe epoch {}: installed={}, status={}, {} sellable base entries, excluded {}",
                    installed.generation(),installed.installed(),installed.report().status(),
                    installed.report().sellQuotes().size(),installed.captureDiagnostics());
        });
    }
}
