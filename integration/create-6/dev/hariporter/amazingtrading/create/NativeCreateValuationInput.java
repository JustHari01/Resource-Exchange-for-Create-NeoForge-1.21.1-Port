/*
 * SPDX-License-Identifier: MIT
 * Create 6.0.10 recipe-input stage. Opt-in and not registered yet.
 */
package dev.hariporter.amazingtrading.create;

import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Ingredient;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Product;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Rule;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

/** Map only material costs proven to be in the exact tagged Create recipe classes. */
public final class NativeCreateValuationInput {
    private static final Set<Class<?>> SUPPORTED=Set.of(CrushingRecipe.class,HauntingRecipe.class,SplashingRecipe.class,
            MillingRecipe.class,CompactingRecipe.class,MixingRecipe.class,PressingRecipe.class,CuttingRecipe.class);
    public record Snapshot(List<Rule> supported,Map<String,Integer> omitted,int seen,int optionalOutputs) {
        public Snapshot {supported=List.copyOf(supported);omitted=Map.copyOf(omitted);}
    }
    public static Snapshot capture(MinecraftServer server) {
        if(!server.isSameThread())throw new IllegalStateException("This recipe manager belongs to the server thread");
        var all=server.getRecipeManager().getRecipes();
        if(all.size()>100_000)throw new IllegalStateException("Recipe scan exceeds verified size");
        var rules=new ArrayList<Rule>();
        Map<String,Integer> omitted=new TreeMap<>();
        int seen=0,optional=0;
        for(RecipeHolder<?> holder:all) {
            if(!(holder.value() instanceof ProcessingRecipe<?,?> recipe))continue;
            seen++;
            if(!SUPPORTED.contains(recipe.getClass())||!recipe.getFluidIngredients().isEmpty()||!recipe.getFluidResults().isEmpty()) {
                omitted.merge("unmapped Create type or nonempty fluid cost/output",1,Integer::sum);continue;
            }
            if(recipe.getIngredients().isEmpty()||recipe.getIngredients().size()>1024 || recipe.getRollableResults().size()>64) {
                omitted.merge("unmapped Create input/output arity",1,Integer::sum);continue;
            }
            var costs=new ArrayList<Ingredient>();
            boolean good=true;
            for(net.minecraft.world.item.crafting.Ingredient slot:recipe.getIngredients()) {
                if(slot.isEmpty()||!slot.isSimple()) {good=false;break;}
                var options=slot.getItems();
                if(options.length==0||options.length>4096){good=false;break;}
                Set<String> choices=new HashSet<>();
                for(ItemStack variant:options) {
                    if(!plain(variant)||variant.getCount()!=1||!variant.getCraftingRemainingItem().isEmpty()){good=false;break;}
                    choices.add(id(variant));
                }
                if(!good)break;
                costs.add(new Ingredient(choices,1));
            }
            if(!good||costs.isEmpty()) {omitted.merge("non-simple Create ingredient or container return",1,Integer::sum);continue;}
            Map<String,Integer> output=new TreeMap<>();
            for(var result:recipe.getRollableResults()) {
                float chance=result.getChance();
                if(!Float.isFinite(chance)||chance<0||chance>1){good=false;break;}
                if(chance<1){optional++;continue;} // released mapping models guaranteed result only
                ItemStack stack=result.getStack();
                if(!plain(stack)||stack.getCount()>65_536){good=false;break;}
                var units=output.merge(id(stack),stack.getCount(),Integer::sum);
                if(units>65_536){good=false;break;}
            }
            if(!good||output.isEmpty()) {omitted.merge("no mappable guaranteed Create result",1,Integer::sum);continue;}
            List<Product> products=output.entrySet().stream().map(e->new Product(e.getKey(),e.getValue())).toList();
            rules.add(new Rule(holder.id().toString(),costs,products));
        }
        return new Snapshot(rules,omitted,seen,optional);
    }
    private static boolean plain(ItemStack stack){return !stack.isEmpty()&&stack.getComponentsPatch().isEmpty();}
    private static String id(ItemStack stack){return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();}
}
