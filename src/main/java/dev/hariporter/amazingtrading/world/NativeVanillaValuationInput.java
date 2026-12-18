/*
 * SPDX-License-Identifier: MIT
 * NeoForge 21.1.268 input bridge for offline-testable trade price derivation.
 */
package dev.hariporter.amazingtrading.world;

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
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

/**
 * Material-only valuation for exact built-in recipe implementations. No executing
 * a craft, expanding untrusted mods' code, or approximating dynamic results.
 * Call on the authoritative server tick after datapack completion; downstream
 * graph solver receives only immutable strings/counts, not live game objects.
 */
public final class NativeVanillaValuationInput {
    private static final Set<Class<?>> SUPPORTED=Set.of(ShapedRecipe.class,ShapelessRecipe.class,
            BlastingRecipe.class,CampfireCookingRecipe.class,SmeltingRecipe.class,SmokingRecipe.class,StonecutterRecipe.class);
    private static final int MAX_INPUTS=1024,MAX_VARIANTS=4096,MAX_SCAN=100_000;

    public record Snapshot(List<Rule> supported,Map<String,Integer> omitted,int seen) {
        public Snapshot {supported=List.copyOf(supported);omitted=Map.copyOf(omitted);}
    }

    public static Snapshot capture(MinecraftServer server) {
        if(!server.isSameThread())throw new IllegalStateException("Snapshot the recipe manager on the server thread");
        var recipes=server.getRecipeManager().getRecipes();
        if(recipes.size()>MAX_SCAN)throw new IllegalStateException("Recipe scan exceeds verified size");
        var compatible=new ArrayList<Rule>();
        Map<String,Integer> omitted=new TreeMap<>();
        for(RecipeHolder<?> holder:recipes) {
            Recipe<?> recipe=holder.value();
            if(!SUPPORTED.contains(recipe.getClass())||recipe.isSpecial()) {
                omitted.merge("unhandled recipe type",1,Integer::sum);
                continue;
            }
            ItemStack out=recipe.getResultItem(server.registryAccess());
            if(!plain(out)||out.getCount()>65536) {
                omitted.merge("empty, dynamic, or component-bearing result",1,Integer::sum);
                continue;
            }
            var ingredients=recipe.getIngredients();
            if(ingredients.isEmpty()||ingredients.size()>MAX_INPUTS) {
                omitted.merge("unsupported input arity",1,Integer::sum);
                continue;
            }
            var computed=new ArrayList<Ingredient>();
            boolean readable=true;
            for(net.minecraft.world.item.crafting.Ingredient slot:ingredients) {
                if(slot.isEmpty())continue; // padding in shaped recipes
                if(!slot.isSimple()){readable=false;break;}
                var choices=slot.getItems();
                if(choices.length==0||choices.length>MAX_VARIANTS){readable=false;break;}
                Set<String> alternatives=new HashSet<>();
                for(ItemStack in:choices) {
                    if(!plain(in)||in.getCount()!=1||!in.getCraftingRemainingItem().isEmpty()) {readable=false;break;}
                    alternatives.add(id(in));
                }
                if(!readable)break;
                computed.add(new Ingredient(alternatives,1));
            }
            if(!readable||computed.isEmpty()) {
                omitted.merge("unvalued/custom component, unresolved tag, or returned ingredient",1,Integer::sum);
                continue;
            }
            compatible.add(new Rule(holder.id().toString(),computed,List.of(new Product(id(out),out.getCount()))));
        }
        return new Snapshot(compatible,omitted,recipes.size());
    }

    private static String id(ItemStack stack){return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();}
    private static boolean plain(ItemStack stack){return !stack.isEmpty()&&stack.getComponentsPatch().isEmpty();}
}
