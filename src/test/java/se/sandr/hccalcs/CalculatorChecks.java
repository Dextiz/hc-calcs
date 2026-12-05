package se.sandr.hccalcs;

import com.google.gson.Gson;
import java.io.Reader;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Experience;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import se.sandr.hccalcs.RecipeCatalog.Recipe;
import se.sandr.hccalcs.RunecraftRecipes.EssencePouch;
import se.sandr.hccalcs.TrainingCalculator.Amulet;
import se.sandr.hccalcs.TrainingCalculator.ElementalStaff;
import se.sandr.hccalcs.TrainingCalculator.Goal;
import se.sandr.hccalcs.TrainingCalculator.Kitchen;
import se.sandr.hccalcs.TrainingCalculator.Result;
import se.sandr.hccalcs.TrainingCalculator.RunecraftHourly;
import se.sandr.hccalcs.TrainingCalculator.Settings;

public final class CalculatorChecks
{
    public static void main(String[] args) throws Exception
    {
        Map<String, RecipeCatalog> data = RecipeCatalog.load(new Gson());
        require(data.size() == HcCalcsPlugin.SKILLS.length, "Calculator catalog");
        int recipes = data.values().stream().mapToInt(catalog -> catalog.rows.size()).sum();
        require(recipes > 500, "Website recipe export");

        Instant now = Instant.parse("2026-11-25T12:00:00Z");
        verifyConstruction(data.get("construction"), now);
        verifyTeleportTablets(data.get("magic"), now);
        verifyBoltEnchantments(data.get("magic"), now);
        MarketSnapshot prices = snapshot("{\"227\":{\"high\":100},\"249\":{\"high\":1000}," +
            "\"221\":{\"high\":200},\"21163\":{\"high\":10000},\"2428\":{\"low\":1600}," +
            "\"377\":{\"high\":200},\"379\":{\"low\":100}}", now);
        RecipeCatalog herbs = data.get("herblore");
        Recipe attack = find(herbs, "Attack potion(4)");
        Settings alchemist = new Settings(Amulet.ALCHEMIST, true, Kitchen.RANGE, false);
        Result potion = TrainingCalculator.calculate(attack, herbs.taxExempt, alchemist, 5, prices, Map.of());
        close(potion.cost, 100 + 1000 + 200 * .9 + 150, "Herblore equipment cost");
        close(potion.netSale, (1600 - 32) * .7875, "Extra doses and GE tax");
        require(potion.inputs.size() == 4, "Amulet charge appears as an ingredient");
        Result override = TrainingCalculator.calculate(attack, herbs.taxExempt, alchemist, 5, prices, Map.of(2428, 2000L));
        close(override.netSale, 1960 * .7875, "Sell override");
        require(Double.isNaN(TrainingCalculator.calculate(attack, herbs.taxExempt, alchemist,
            5, MarketSnapshot.EMPTY, Map.of()).gpPerXp), "Missing quotes stay unknown");
        Goal goal = TrainingCalculator.goal(attack, potion, alchemist, 5, Experience.getXpForLevel(6) - 26, 6);
        require(goal.attempts == 2, "Goal uses actual XP");
        close(goal.net, 2 * (potion.cost - potion.netSale), "Goal net cost");
        SkillProgress exact = SkillProgress.resolve(20, Experience.getXpForLevel(6) - 26, 99, null);
        require(exact.level == 5 && TrainingCalculator.goal(attack, potion, alchemist, exact.level, exact.xp, 6).attempts == 2,
            "Exact XP overrides the saved level and determines the actions to goal");
        require(SkillProgress.resolve(99, 0, 99, null).level == 1, "Zero exact XP is a level 1 start");
        require(SkillProgress.resolve(0, Experience.MAX_SKILL_XP, null, null).level == 99,
            "XP above level 99 keeps the real level capped at 99");
        require(SkillProgress.resolve(0, null, 5, exact.xp).xp == exact.xp, "Auto uses live XP");
        require(SkillProgress.resolve(5, null, 5, exact.xp).xp == Experience.getXpForLevel(5),
            "Manual levels use the start of the level");

        RecipeCatalog cooking = data.get("cooking");
        Recipe lobster = find(cooking, "Lobster");
        Settings range = new Settings(Amulet.NONE, false, Kitchen.RANGE, false);
        Settings hosidius = new Settings(Amulet.NONE, false, Kitchen.HOSIDIUS_ELITE, true);
        Result burn = TrainingCalculator.calculate(lobster, cooking.taxExempt, range, 40, prices, Map.of());
        Result equipped = TrainingCalculator.calculate(lobster, cooking.taxExempt, hosidius, 40, prices, Map.of());
        close(burn.success, 156 / 256.0, "Range success chance");
        close(equipped.success, 206 / 256.0, "Hosidius and gauntlet success chance");
        close(burn.gpPerXp, (100 * burn.success - 200) / (120 * burn.success), "True GP/XP");
        Goal cookingGoal = TrainingCalculator.goal(lobster, burn, range, 40, null, 45);
        require(cookingGoal.attempts > (Experience.getXpForLevel(45) - Experience.getXpForLevel(40)) / 120.0,
            "Cooking goal counts failed attempts");

        verifyRunecraft(data.get("runecraft"), now);

        long day = Instant.parse("2026-11-24T00:00:00Z").getEpochSecond();
        MarketSnapshot volume = MarketSnapshot.read(new StringReader("{\"timestamp\":" + day +
            ",\"data\":{\"377\":{\"highPriceVolume\":120},\"379\":{\"lowPriceVolume\":100}}}"), now, true);
        require(TrainingCalculator.meetsVolume(burn, lobster, volume, MarketSnapshot.DEFAULT_MIN_TRADE_VOLUME),
            "The default accepts 100 trades and uses the buy and sell sides");
        require(!TrainingCalculator.meetsVolume(burn, lobster, volume, 101), "Sell volume below threshold");
        require(TrainingCalculator.meetsVolume(burn, lobster, MarketSnapshot.EMPTY, 0), "0 disables the volume filter");
        try
        {
            MarketSnapshot.read(new StringReader("{\"timestamp\":" + (day + 86400) + ",\"data\":{}}"), now, true);
            throw new AssertionError("Open UTC day was accepted");
        }
        catch (IllegalArgumentException expected)
        {
            // The unfinished UTC day must never pass the volume filter.
        }

        if (args.length == 2)
        {
            try (Reader livePrices = Files.newBufferedReader(Path.of(args[0]));
                Reader liveVolume = Files.newBufferedReader(Path.of(args[1])))
            {
                MarketSnapshot hcPrices = MarketSnapshot.read(livePrices, Instant.now(), false);
                MarketSnapshot hcVolume = MarketSnapshot.read(liveVolume, Instant.now(), true);
                require(Double.isFinite(hcPrices.buy(227)), "Live vial price");
                require(Double.isFinite(hcVolume.buy(227)), "Live vial buy volume");
                System.out.println("Live HCW price and volume payloads verified");
            }
        }
        System.out.println("HCW Calcs checks passed for " + recipes + " training recipes");
        UtilityChecks.verify(args);
        verifyMarketRequests();
    }

    private static void verifyConstruction(RecipeCatalog catalog, Instant now)
    {
        require(catalog.rows.stream().filter(row -> row.plankComparison).count() == 7, "Seven plank comparisons");
        require(catalog.rows.stream().filter(row -> !row.plankComparison).count() == 23, "Construction training methods");
        MarketSnapshot prices = snapshot("{\"8778\":{\"high\":600},\"8782\":{\"high\":2540},\"31432\":{\"high\":3400}," +
            "\"4823\":{\"high\":100},\"1941\":{\"high\":20},\"31976\":{\"low\":2500}}", now);
        Settings settings = new Settings(Amulet.NONE, false, Kitchen.RANGE, false);
        Recipe plank = find(catalog, "Oak plank");
        Result plankRate = TrainingCalculator.calculate(plank, catalog.taxExempt, settings, 33, prices, Map.of());
        close(plankRate.gpPerXp, -10, "Oak plank price per XP");
        Recipe mahogany = find(catalog, "Mahogany plank");
        Result mahoganyRate = TrainingCalculator.calculate(mahogany, catalog.taxExempt, settings, 51, prices, Map.of());
        Goal plankGoal = TrainingCalculator.goal(mahogany, mahoganyRate, settings, 51, null, 60);
        require(plankGoal != null && plankGoal.attempts == 1156, "Compare planks estimates whole planks for level 51 to 60");
        close(plankGoal.gross, 2_936_240, "Compare planks shows total buy cost");
        close(plankGoal.net, plankGoal.gross, "Compare planks has no resale");
        Goal exactPlankGoal = TrainingCalculator.goal(mahogany, mahoganyRate, settings, 59, Experience.getXpForLevel(60) - 141, 60);
        require(exactPlankGoal != null && exactPlankGoal.attempts == 2, "Compare planks uses exact XP when available");

        Recipe larder = find(catalog, "Oak larder");
        Result build = TrainingCalculator.calculate(larder, catalog.taxExempt, settings, 33, prices, Map.of());
        close(build.cost, 4800, "Oak larder input cost");
        require(build.outputs.isEmpty() && build.netSale == 0, "Furniture has no resale");
        Goal goal = TrainingCalculator.goal(larder, build, settings, 33, 18_247, 34);
        require(goal.attempts == 5, "Larders needed to reach goal XP");
        close(goal.net, 24_000, "Net Construction goal cost");

        Recipe kit = find(catalog, "Camphor repair kit");
        Result batch = TrainingCalculator.calculate(kit, catalog.taxExempt, settings, 66, prices, Map.of());
        close(batch.cost, 7900, "Repair kit batch costs include paste and nails");
        close(batch.netSale, 4900, "Two repair kits sold after tax");
        Result override = TrainingCalculator.calculate(kit, catalog.taxExempt, settings, 66, prices, Map.of(31976, 5000L));
        close(override.gpPerXp, 1900.0 / 255, "Repair kit sell override updates profit");
    }

    private static void verifyTeleportTablets(RecipeCatalog catalog, Instant now)
    {
        require(catalog.rows.stream().filter(row -> row.tablet).count() == 10, "Ten POH teleport tablets");
        Recipe varrock = find(catalog, "Varrock teleport");
        Recipe watchtower = find(catalog, "Watchtower teleport");
        require(varrock.level == 25 && varrock.xp == 35 && varrock.note.contains("Oak lectern"), "Varrock requirements");
        MarketSnapshot prices = snapshot("{\"1761\":{\"high\":150},\"563\":{\"high\":200}," +
            "\"556\":{\"high\":5},\"554\":{\"high\":6},\"557\":{\"high\":5},\"8007\":{\"low\":500}," +
            "\"8012\":{\"low\":700}}", now);
        Settings full = new Settings(Amulet.NONE, false, Kitchen.RANGE, false);
        Result base = TrainingCalculator.calculate(varrock, catalog.taxExempt, full, 26, prices, Map.of());
        close(base.cost, 371, "Tablet cost includes soft clay and runes");
        close(base.gpPerXp, 129.0 / 35, "Varrock tablets sell tax-free");
        close(TrainingCalculator.calculate(watchtower, catalog.taxExempt, full, 58, prices, Map.of()).netSale,
            686, "Watchtower tablets incur GE tax");
        Settings equipped = new Settings(Amulet.NONE, false, Kitchen.RANGE, false, 28, ElementalStaff.SMOKE, true);
        Result adjusted = TrainingCalculator.calculate(varrock, catalog.taxExempt, equipped, 26, prices, Map.of(8007, 300L));
        close(adjusted.cost, 355, "Smoke staff replaces both runes and Phials adds 5 GP");
        require(adjusted.inputs.size() == 2, "Staff runes are removed from bought inputs");
        Goal goal = TrainingCalculator.goal(varrock, adjusted, equipped, 26, 8740, 27);
        require(goal.attempts == 29, "Teleport tablet goal uses exact experience");
        close(goal.net, 1595, "Tablet goal includes sell override");

        long day = now.truncatedTo(ChronoUnit.DAYS).minus(1, ChronoUnit.DAYS).getEpochSecond();
        MarketSnapshot volume = MarketSnapshot.read(new StringReader("{\"timestamp\":" + day +
            ",\"data\":{\"1761\":{\"highPriceVolume\":30},\"563\":{\"highPriceVolume\":30}," +
            "\"8007\":{\"lowPriceVolume\":30}}}"), now, true);
        require(TrainingCalculator.meetsVolume(adjusted, varrock, volume, 30) &&
            !TrainingCalculator.meetsVolume(base, varrock, volume, 30), "Volume ignores runes provided by a staff");
    }

    private static void verifyBoltEnchantments(RecipeCatalog catalog, Instant now)
    {
        require(catalog.rows.stream().filter(row -> row.boltEnchant).count() == 22, "All 22 bolt variants");
        Recipe sapphire = find(catalog, "Sapphire bolts (e)");
        require(sapphire.level == 7 && sapphire.xp == 17.5, "Sapphire Magic level and XP per cast");
        Recipe ruby = find(catalog, "Ruby bolts (e)");
        Recipe rubyDragon = find(catalog, "Ruby dragon bolts (e)");
        Recipe diamondAscension = find(catalog, "Diamond ascension bolts (e)");
        require(rubyDragon.level == ruby.level && rubyDragon.xp == ruby.xp && rubyDragon.outputs.get(0).id() == 21944,
            "Dragon variants use the same spell with a separate GE item");
        require(diamondAscension.level == 57 && diamondAscension.outputs.get(0).id() == 34696,
            "Ascension enchantment uses the Diamond spell");

        MarketSnapshot prices = snapshot("{\"9339\":{\"high\":100},\"9242\":{\"low\":180}," +
            "\"564\":{\"high\":80},\"554\":{\"high\":3},\"565\":{\"high\":200}}", now);
        Settings normal = new Settings(Amulet.NONE, false, Kitchen.RANGE, false);
        Result base = TrainingCalculator.calculate(ruby, catalog.taxExempt, normal, 49, prices, Map.of());
        close(base.cost, 1295, "Buys ten Ruby bolts and runes for one cast");
        close(base.netSale, 1770, "Sells ten enchanted bolts at the per-item tax rate");
        close(base.gpPerXp, 475.0 / 59, "Net profit divided by Magic XP per cast");

        Settings staff = new Settings(Amulet.NONE, false, Kitchen.RANGE, false, 28, ElementalStaff.FIRE, true);
        Result adjusted = TrainingCalculator.calculate(ruby, catalog.taxExempt, staff, 49, prices, Map.of(9242, 200L));
        close(adjusted.cost, 1280, "Staff replaces fire runes without adding Phials");
        close(adjusted.netSale, 1960, "Editable sale quote is taxed for each bolt");
        Goal goal = TrainingCalculator.goal(ruby, adjusted, staff, 49, Experience.getXpForLevel(50) - 60, 50);
        require(goal.attempts == 2, "Goal rounds up to full casts");
        close(goal.net, -1360, "Goal profit covers every bolt enchanted");

        Recipe jade = find(catalog, "Jade bolts (e)");
        Result untradeable = TrainingCalculator.calculate(jade, catalog.taxExempt, normal, 14, prices, Map.of());
        require(jade.inputs.get(0).id() == null && jade.outputs.get(0).id() == null && Double.isNaN(untradeable.gpPerXp),
            "Regular Jade bolts have XP but no GE profit");
    }

    private static void verifyRunecraft(RecipeCatalog catalog, Instant now)
    {
        require(catalog.rows.size() == 24, "Runecraft methods");
        Set<EssencePouch> regularPouches = Set.of(EssencePouch.SMALL, EssencePouch.MEDIUM,
            EssencePouch.LARGE, EssencePouch.GIANT);
        close(RunecraftRecipes.pouchLoad(49, 25, regularPouches).total, 32, "Only level-unlocked pouches count");
        RunecraftRecipes.PouchLoad filledPouches = RunecraftRecipes.pouchLoad(75, 25, regularPouches);
        close(filledPouches.loose, 21, "Regular pouches occupy one slot each");
        close(filledPouches.total, 51, "Regular pouch contents extend the trip");
        Set<EssencePouch> colossal = Set.of(EssencePouch.COLOSSAL, EssencePouch.GIANT);
        close(RunecraftRecipes.pouchLoad(25, 25, colossal).total, 32, "Level 25 colossal capacity");
        close(RunecraftRecipes.pouchLoad(50, 25, colossal).total, 40, "Level 50 colossal capacity");
        close(RunecraftRecipes.pouchLoad(84, 25, colossal).total, 51, "Colossal uses the level 75 tier until 85");
        close(RunecraftRecipes.pouchLoad(85, 25, colossal).total, 64, "Colossal replaces regular pouches");
        MarketSnapshot quotes = snapshot("{\"7936\":{\"high\":4},\"561\":{\"low\":100}," +
            "\"565\":{\"low\":250},\"4699\":{\"low\":24},\"557\":{\"high\":6}," +
            "\"1440\":{\"high\":375},\"5521\":{\"high\":1600}}", now);
        Settings settings = new Settings(Amulet.NONE, false, Kitchen.RANGE, false, 25);
        Recipe nature = find(catalog, "Nature rune");
        Result single = TrainingCalculator.calculate(nature, catalog.taxExempt, settings, 90, quotes, Map.of());
        Result doubled = TrainingCalculator.calculate(nature, catalog.taxExempt, settings, 91, quotes, Map.of());
        close(single.outputs.get(0).quantity(), 1, "Single nature rune at level 90");
        close(doubled.outputs.get(0).quantity(), 2, "Double nature runes at level 91");
        close(doubled.gpPerXp, (196 - 4) / 9.0, "Extra runes increase sale revenue without adding XP");
        Result override = TrainingCalculator.calculate(nature, catalog.taxExempt, settings, 91, quotes, Map.of(561, 150L));
        close(override.netSale, 294, "Runecraft respects output sell overrides");
        close(nature.runecraft.goalRunes(90, Experience.getXpForLevel(91) - 9, 9, 26, 25), 27,
            "A new multiplier starts after the altar use that earned the level");
        RunecraftHourly natureRate = TrainingCalculator.runecraftHourly(nature, doubled, 25,
            nature.runecraft.defaultEssencePerRun(25), nature.runecraft.defaultRunsPerHour);
        close(natureRate.xp, 12_375, "Estimated hourly XP uses essence per trip and trips per hour");
        close(natureRate.runes, 2_750, "Hourly runes include the level 91 multiplier");
        close(natureRate.buyCost, 5_500, "Hourly buy cost includes all essence");
        close(natureRate.profit, 264_000, "Hourly revenue accounts for GE tax and buy costs");

        Recipe lava = find(catalog, "Lava rune");
        Result combined = TrainingCalculator.calculate(lava, catalog.taxExempt, settings, 23, quotes, Map.of());
        close(combined.cost, 29, "Lava includes one talisman and necklace charge per 25 essence");
        close(combined.gpPerXp, -5 / 10.5, "Lava is a loss per XP when inputs exceed the sale value");
        Goal partial = TrainingCalculator.goal(lava, combined, settings, 23, Experience.getXpForLevel(24) - 10, 24);
        close(partial.gross, 485, "A partial altar use still consumes a full talisman and necklace charge");
        RunecraftHourly lavaRate = TrainingCalculator.runecraftHourly(lava, combined, 25, 40, 30.5);
        close(lavaRate.xp, 12_810, "Custom fractional runs per hour");
        close(lavaRate.runes, 1_220, "Custom essence per run");
        close(lavaRate.buyCost, 41_175, "Hourly buy cost includes both altar uses on each trip");
        close(lavaRate.profit, -11_895, "Two altar uses billed per trip, including the partial use");

        Recipe blood = find(catalog, "Blood rune (Arceuus)");
        Result gathered = TrainingCalculator.calculate(blood, catalog.taxExempt, settings, 77, quotes, Map.of());
        close(gathered.cost, 0, "Dark essence has no market purchase cost");
        close(gathered.gpPerXp, 245 / 23.8, "Arceuus blood rune profit per XP");
        RunecraftHourly arceuusRate = TrainingCalculator.runecraftHourly(blood, gathered, 25,
            blood.runecraft.defaultEssencePerRun(filledPouches.total), blood.runecraft.defaultRunsPerHour);
        close(arceuusRate.runes, 1_470, "Arceuus dark essence trips include both inventories");
    }

    private static void verifyMarketRequests() throws Exception
    {
        Instant priceTime = Instant.parse("2026-11-25T12:00:00Z");
        long previousDay = Instant.now().truncatedTo(ChronoUnit.DAYS).minus(1, ChronoUnit.DAYS).getEpochSecond();
        Map<String, String> payloads = Map.of(
            "/api/v2/osrs-hc/latest", "{\"data\":{\"227\":{\"high\":100}}}",
            "/api/v2/osrs-hc/24h", "{\"timestamp\":" + previousDay +
                ",\"data\":{\"227\":{\"highPriceVolume\":100}}}",
            "/api/v2/osrs-hc/mapping", "[{\"id\":227,\"name\":\"Vial of water\",\"highalch\":2,\"members\":false}]");
        ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain ->
        {
            Request request = chain.request();
            requests.add(request);
            String payload = payloads.getOrDefault(request.url().encodedPath(), "");
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Date", "Wed, 25 Nov 2026 12:00:00 GMT")
                .body(ResponseBody.create(MediaType.parse("application/json"), payload)).build();
        }).build();
        try
        {
            MarketClient marketClient = new MarketClient(http);
            CompletableFuture<MarketSnapshot> prices = new CompletableFuture<>();
            CompletableFuture<MarketSnapshot> volume = new CompletableFuture<>();
            CompletableFuture<List<AlchemyCalculator.AlchItem>> items = new CompletableFuture<>();
            marketClient.fetch(false, prices::complete);
            marketClient.fetch(true, volume::complete);
            marketClient.fetchItems(items::complete);
            MarketSnapshot snapshot = prices.get(5, TimeUnit.SECONDS);
            require(snapshot != null && snapshot.asOf.equals(priceTime) && snapshot.buy(227) == 100,
                "Price fetch uses the direct API's Date header");
            require(volume.get(5, TimeUnit.SECONDS).tradeCount(227, true) == 100, "HCW volume response");
            require(items.get(5, TimeUnit.SECONDS).size() == 1, "HCW mapping response");
            require(requests.size() == 3 && requests.stream().allMatch(request ->
                request.url().isHttps() && request.url().host().equals("prices.runescape.wiki")
                    && payloads.containsKey(request.url().encodedPath()) && request.url().query() == null
                    && request.method().equals("GET") && request.body() == null
                    && request.header("User-Agent").startsWith("HCW Calcs")),
                "Public HCW requests go directly to the Wiki and carry the plugin's User-Agent");
        }
        finally
        {
            http.dispatcher().executorService().shutdown();
        }
    }

    private static MarketSnapshot snapshot(String items, Instant now)
    {
        return MarketSnapshot.read(new StringReader("{\"data\":" + items + "}"), now, false);
    }

    private static Recipe find(RecipeCatalog catalog, String name)
    {
        return catalog.rows.stream().filter(row -> row.name.equals(name)).findFirst().orElseThrow();
    }

    private static void close(double actual, double expected, String label)
    {
        require(Math.abs(actual - expected) < 0.00001, label + " expected " + expected + " but was " + actual);
    }

    private static void require(boolean condition, String label)
    {
        if (!condition)
        {
            throw new AssertionError(label);
        }
    }
}
