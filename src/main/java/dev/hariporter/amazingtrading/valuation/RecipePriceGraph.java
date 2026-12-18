/*
 * SPDX-License-Identifier: MIT
 * Independent P1 value-graph core for Create: Amazing Trading; no game APIs.
 */
package dev.hariporter.amazingtrading.valuation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Deterministic rational ingredient costs. A partial/nonconvergent scan must not become live prices. */
public final class RecipePriceGraph {
    private static final Pattern RESOURCE=Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private static final int MAX_VARIANTS=4096, MAX_BITS=4096;
    private static final int MAX_SEEDS=100_000, MAX_RECIPES=100_000, MAX_VISITS=2_000_000;
    private static final long MAX_WORK=50_000_000;
    private static final Fraction ZERO=new Fraction(BigInteger.ZERO,BigInteger.ONE);

    private RecipePriceGraph(){}

    /** A positive fixed amount is an explicit administrator/default seed. Zero explicitly disables the item. */
    public record Seed(String item,BigInteger points) {
        public Seed {
            checkedId(item);
            if(Objects.requireNonNull(points).signum()<0||points.bitLength()>MAX_BITS)
                throw new IllegalArgumentException("Out-of-range seed value");
        }
    }
    /** One consumed slot/group; any variant of a tag/ingredient can fulfill a unit. */
    public record Ingredient(Set<String> variants,int units) {
        public Ingredient {
            variants=Set.copyOf(variants);
            if(variants.isEmpty()||variants.size()>MAX_VARIANTS||units<1||units>65536)
                throw new IllegalArgumentException("Out-of-range ingredient");
            variants.forEach(RecipePriceGraph::checkedId);
        }
    }
    public record Product(String item,int units) {
        public Product {
            checkedId(item);
            if(units<1||units>65536)throw new IllegalArgumentException("Out-of-range product count");
        }
    }
    /**
     * Only a source adapter can supply verified guaranteed results and consumed ingredients.
     * Probabilistic items, kept tools, and fluid conversions that depend on unmodeled costs
     * cannot be guessed. Multiple guaranteed products must be distinct and preaggregated.
     */
    public record Rule(String recipeId,List<Ingredient> costs,List<Product> guaranteedResults) {
        public Rule {
            checkedId(recipeId);
            costs=List.copyOf(costs);
            guaranteedResults=List.copyOf(guaranteedResults);
            if(costs.isEmpty()||costs.size()>1024||guaranteedResults.isEmpty()||guaranteedResults.size()>64)
                throw new IllegalArgumentException("Unsupported recipe arity");
            Set<String> unique=new HashSet<>();
            for(Product p:guaranteedResults)if(!unique.add(p.item()))
                throw new IllegalArgumentException("Aggregate identical returned products before mapping");
        }
    }
    public record Quote(BigInteger points,String evidence) {}
    public enum Status { CONVERGED, VISIT_LIMIT, WORK_LIMIT, VALUE_LIMIT }
    public record Report(Status status,Map<String,Quote> sellQuotes,int rounds,int ruleVisits,
                         int recipesWithoutAllPrices,int recipesWithPartlyValuedAlternatives,
                         int zeroOrNegativeCandidates) {
        public Report {sellQuotes=Map.copyOf(sellQuotes);}
        public boolean publishable(){return status==Status.CONVERGED;}
    }
    private record Entry(Fraction value,String evidence) {}
    private record Cost(Fraction value,boolean partlyValued) {}

    public static Report solve(List<Seed> seeds,List<Rule> recipes,int maxVisits) {
        if(seeds.size()>MAX_SEEDS||recipes.size()>MAX_RECIPES||maxVisits<1||maxVisits>MAX_VISITS)
            throw new IllegalArgumentException("Unsupported graph size/budget");
        Map<String,Entry> price=new HashMap<>();
        Set<String> fixed=new HashSet<>();
        for(Seed seed:seeds) {
            if(!fixed.add(seed.item()))throw new IllegalArgumentException("Duplicate seed: "+seed.item());
            if(seed.points().signum()>0)price.put(seed.item(),new Entry(new Fraction(seed.points(),BigInteger.ONE),"fixed:"+seed.item()));
        }
        List<Rule> sorted=new ArrayList<>(recipes);
        sorted.sort(Comparator.comparing(Rule::recipeId));
        for(int i=1;i<sorted.size();i++)if(sorted.get(i-1).recipeId().equals(sorted.get(i).recipeId()))
            throw new IllegalArgumentException("Duplicate recipe: "+sorted.get(i).recipeId());

        Map<String,Long> measuredWeights=new HashMap<>();
        for(Rule rule:sorted) {
            long cost=(long)rule.guaranteedResults().size()*rule.guaranteedResults().size();
            for(Ingredient i:rule.costs())cost+=i.variants().size();
            measuredWeights.put(rule.recipeId(),cost);
        }
        long work=0;
        int rounds=0,visits=0;
        boolean changed;
        int missing=0,partial=0,nonpositive=0;
        try {
            do {
                rounds++;changed=false;missing=0;partial=0;nonpositive=0;
                for(Rule recipe:sorted) {
                    if(visits==maxVisits)return new Report(Status.VISIT_LIMIT,Map.of(),rounds,visits,missing,partial,nonpositive);
                    long weight=measuredWeights.get(recipe.recipeId());
                    if(weight>MAX_WORK-work)return new Report(Status.WORK_LIMIT,Map.of(),rounds,visits,missing,partial,nonpositive);
                    work+=weight;
                    visits++;
                    Optional<Cost> cost=cost(recipe,price);
                    if(cost.isEmpty()){missing++;continue;}
                    if(cost.get().partlyValued())partial++;
                    boolean missingByproduct=false;
                    for(Product product:recipe.guaranteedResults()) {
                        if(fixed.contains(product.item()))continue;
                        Fraction costOfOutput=cost.get().value();
                        for(Product other:recipe.guaranteedResults()) {
                            if(product.item().equals(other.item()))continue;
                            // Use only externally fixed byproduct prices. A derived co-product's
                            // price can decrease later and make this earlier net cost too low.
                            if(!fixed.contains(other.item())){missingByproduct=true;costOfOutput=null;break;}
                            Entry known=price.get(other.item());
                            if(known!=null)costOfOutput=costOfOutput.subtract(known.value().multiply(other.units()));
                            // Fixed zero is explicitly valueless but unknown/derived is not zero.
                        }
                        if(costOfOutput==null)continue;
                        if(costOfOutput.n().signum()<=0){nonpositive++;continue;}
                        Fraction unit=costOfOutput.divide(product.units());
                        Entry prior=price.get(product.item());
                        if(prior==null||unit.compareTo(prior.value())<0) {
                            price.put(product.item(),new Entry(unit,"recipe:"+recipe.recipeId()));
                            changed=true;
                        }
                    }
                    if(missingByproduct)missing++;
                }
            } while(changed);
        } catch(ValueBudgetExceeded tooLarge) {
            return new Report(Status.VALUE_LIMIT,Map.of(),rounds,visits,missing,partial,nonpositive);
        }
        Map<String,Quote> out=new TreeMap<>();
        price.forEach((item,entry)->{
            BigInteger ticks=entry.value().n().divide(entry.value().d());
            if(ticks.signum()>0)out.put(item,new Quote(ticks,entry.evidence()));
        });
        return new Report(Status.CONVERGED,out,rounds,visits,missing,partial,nonpositive);
    }

    private static Optional<Cost> cost(Rule rule,Map<String,Entry> prices) {
        Fraction weight=ZERO;
        boolean partial=false;
        for(Ingredient ingredient:rule.costs()) {
            Fraction cheapest=null;
            for(String idea:ingredient.variants()) {
                Entry quote=prices.get(idea);
                if(quote==null){partial=true;continue;}
                if(cheapest==null||quote.value().compareTo(cheapest)<0)cheapest=quote.value();
            }
            if(cheapest==null)return Optional.empty();
            weight=weight.add(cheapest.multiply(ingredient.units()));
        }
        return Optional.of(new Cost(weight,partial));
    }

    private static void checkedId(String item) {
        if(item==null||item.length()>192||!RESOURCE.matcher(item).matches())
            throw new IllegalArgumentException("Invalid registry id");
    }
    private static final class ValueBudgetExceeded extends RuntimeException {
        private static final long serialVersionUID=1L;
    }
    private record Fraction(BigInteger n,BigInteger d) implements Comparable<Fraction> {
        private Fraction {
            if(d.signum()<=0)throw new IllegalArgumentException("Invalid divisor");
            BigInteger gcd=n.gcd(d);
            n=n.divide(gcd);
            d=d.divide(gcd);
            if(n.bitLength()>MAX_BITS||d.bitLength()>MAX_BITS)throw new ValueBudgetExceeded();
        }
        private Fraction add(Fraction other) {
            return new Fraction(n.multiply(other.d).add(other.n.multiply(d)),d.multiply(other.d));
        }
        private Fraction subtract(Fraction other) {
            return new Fraction(n.multiply(other.d).subtract(other.n.multiply(d)),d.multiply(other.d));
        }
        private Fraction multiply(int factor){return new Fraction(n.multiply(BigInteger.valueOf(factor)),d);}
        private Fraction divide(int factor){return new Fraction(n,d.multiply(BigInteger.valueOf(factor)));}
        @Override public int compareTo(Fraction other){return n.multiply(other.d).compareTo(other.n.multiply(d));}
    }
}
