/*
 * SPDX-License-Identifier: MIT
 */
package dev.hariporter.amazingtrading.valuation;

import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Ingredient;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Product;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Report;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Rule;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Seed;
import dev.hariporter.amazingtrading.valuation.RecipePriceGraph.Status;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public final class RecipePriceGraphTest {
    private static final String IRON="minecraft:iron_ingot",NUG="minecraft:iron_nugget",DEEP="test:deep",BACK="test:return",
            OTHER="test:wool",FUEL="test:fuel",MILL="test:powder",JUNK="test:no_value",CYCLE_A="test:cycle_a",
            CYCLE_B="test:cycle_b",TINY="test:tiny",TINY_COMBINED="test:tiny_combined",LOCKED="test:locked",SPAWN="test:spawn";
    private static int assertions;
    public static void main(String[] argv){
        List<Seed> seeds=List.of(seed(IRON,32),seed(OTHER,8),seed(FUEL,3),seed(BACK,2),seed(LOCKED,0));
        var basic=List.of(
            rule("test:nugget",List.of(in(1,IRON)),one(NUG,9)),
            rule("test:iron",List.of(in(9,NUG)),one(IRON,1)),
            rule("test:tag",List.of(in(1,IRON,OTHER,JUNK),in(2,FUEL)),one(DEEP,2)),
            rule("test:alternate",List.of(in(1,IRON)),one(DEEP,2)),
            rule("test:mult",List.of(in(1,OTHER),in(2,FUEL)),one(MILL,2),one(BACK,3)),
            rule("test:no_anchor",List.of(in(1,JUNK)),one("test:no_anchor",1)),
            rule("test:unseeded_a",List.of(in(1,CYCLE_B)),one(CYCLE_A,1)),
            rule("test:unseeded_b",List.of(in(1,CYCLE_A)),one(CYCLE_B,1)),
            rule("test:tiny",List.of(in(1,FUEL)),one(TINY,9)),
            rule("test:tiny_craft",List.of(in(9,TINY)),one(TINY_COMBINED,1)),
            rule("test:blocked",List.of(in(1,IRON)),one(LOCKED,1)),
            rule("test:unmapped_return",List.of(in(1,OTHER)),one("test:no_guess",1),one("test:unknown_return",1))
        );
        Report r=RecipePriceGraph.solve(seeds,basic,2000);
        t(r.status()==Status.CONVERGED,"basic graph converged");
        t(r.publishable(),"only a converged report exposes quotes");
        t(points(r,IRON)==32,"fixed original seed is not overridden by reverse crafting");
        t(points(r,NUG)==3,"fraction rounded only when exposed as whole RP");
        t(points(r,DEEP)==7,"cheapest tagged variant and all consumed costs counted");
        t(points(r,MILL)==4,"known returned product credited only once");
        t(points(r,BACK)==2,"guaranteed byproduct's fixed seed retained");
        t(!r.sellQuotes().containsKey(TINY),"fraction below one is not granted a false sell price");
        t(points(r,TINY_COMBINED)==3,"fractional value stays usable by downstream recipes");
        t(!r.sellQuotes().containsKey(LOCKED),"explicitly disabled item is not rediscovered");
        t(!r.sellQuotes().containsKey(CYCLE_A)&&!r.sellQuotes().containsKey(CYCLE_B),"unanchored cycle cannot create RP");
        t(!r.sellQuotes().containsKey("test:no_guess"),"no invented split between unpriced guaranteed byproducts");
        t(r.recipesWithoutAllPrices()>=4,"unresolved recipes counted accurately enough for inspection");
        t(r.recipesWithPartlyValuedAlternatives()==1,"missing tag alternative surfaced");
        t(r.sellQuotes().get(DEEP).evidence().equals("recipe:test:tag"),"cheapest derivation provenance");
        var reversed=new ArrayList<>(basic);Collections.reverse(reversed);
        t(RecipePriceGraph.solve(seeds,reversed,2000).equals(r),"input iteration order cannot change result");
        var have=List.of(rule("test:base",List.of(in(1,FUEL)),one(SPAWN,1)),
                rule("test:self_copy",List.of(in(1,SPAWN)),one(SPAWN,2)));
        var capped=RecipePriceGraph.solve(seeds,have,10);
        t(capped.status()==Status.VISIT_LIMIT&&!capped.publishable(),"nonconvergent inflation hits hard work budget");
        t(capped.sellQuotes().isEmpty(),"incomplete calculation cannot disclose deployable prices");
        t(capped.ruleVisits()==10,"visit counter reached but never exceeded budget");
        var zero=RecipePriceGraph.solve(seeds,List.of(rule("test:no_new_credit",List.of(in(1,FUEL)),one(SPAWN,1),one(BACK,2))),100);
        t(!zero.sellQuotes().containsKey(SPAWN)&&zero.zeroOrNegativeCandidates()==1,"nonpositive net cost diagnosed; never mint free credit");
        var byproducts=List.of(rule("test:derive_back",List.of(in(1,FUEL)),one(SPAWN,1)),
                rule("test:create_sibling",List.of(in(1,IRON)),one("test:sibling",1),one(SPAWN,1)),
                rule("test:fixed_zero_return",List.of(in(1,IRON)),one("test:kept",1),one(LOCKED,1)));
        var bp=RecipePriceGraph.solve(seeds,byproducts,100);
        t(!bp.sellQuotes().containsKey("test:sibling"),"mutable derived coproduct cannot undercut earlier net cost");
        t(points(bp,"test:kept")==32,"fixed zero co-product is not guessed or charged");
        fail(()->RecipePriceGraph.solve(seeds,List.of(basic.get(0),basic.get(0)),100),"duplicate recipe ids rejected");
        fail(()->RecipePriceGraph.solve(List.of(seed(IRON,1),seed(IRON,0)),List.of(),100),"ambiguous fixed seed rejected");
        fail(()->rule("test:dup",List.of(in(1,IRON)),one(OTHER,1),one(OTHER,1)),"unaggregated duplicate products rejected");
        fail(()->in(0,IRON),"zero ingredient count rejected");
        fail(()->rule("test:free",List.of(),one(IRON,1)),"free recipe cannot generate RP");
        System.out.println("RecipePriceGraphTest: "+assertions+" assertions passed");
    }
    private static long points(Report r,String id){return r.sellQuotes().get(id).points().longValueExact();}
    private static Seed seed(String id,long n){return new Seed(id,BigInteger.valueOf(n));}
    private static Ingredient in(int n,String...ids){return new Ingredient(Set.of(ids),n);}
    private static Product one(String id,int n){return new Product(id,n);}
    private static Rule rule(String id,List<Ingredient> i,Product...o){return new Rule(id,i,List.of(o));}
    private static void t(boolean b,String s){if(!b)throw new AssertionError(s);assertions++;}
    private static void fail(Runnable action,String label){
        try{action.run();}catch(IllegalArgumentException expected){assertions++;return;}throw new AssertionError(label);
    }
}
