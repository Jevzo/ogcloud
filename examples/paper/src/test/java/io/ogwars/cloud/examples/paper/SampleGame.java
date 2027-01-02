package io.ogwars.cloud.examples.paper;

import io.ogwars.cloud.examples.api.Mode;
import io.ogwars.cloud.examples.api.Network;
import io.ogwars.cloud.examples.api.Period;
import io.ogwars.cloud.examples.api.Round;
import io.ogwars.cloud.examples.api.Standing;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** A game as somebody else would write it: in Java, knowing nothing but the API. */
final class SampleGame {
    private final Network network;

    SampleGame(Network network) {
        this.network = network;
    }

    CompletableFuture<Void> start() {
        Map<String, String> stats = new LinkedHashMap<>();
        stats.put("wins", "Wins");
        stats.put("kills", "Kills");
        return network.getStats().register(new Mode("sample", "Sample", stats, "wins"));
    }

    CompletableFuture<Void> end(UUID winner, Map<UUID, Integer> kills) {
        Round round = new Round("sample").count(winner, "wins", 1).earn(winner, 50);
        kills.forEach((player, amount) -> round.count(player, "kills", amount).earn(player, amount * 5L));
        return network.getStats().finish(round);
    }

    CompletableFuture<List<Standing>> best() {
        return network.getStats().top("sample", Period.ALL_TIME, 10);
    }

    /** Friends of a party play on one team. */
    CompletableFuture<Integer> team(UUID player) {
        return network.getParties().of(player).thenApply(party -> party.map(it -> it.getMembers().size()).orElse(1));
    }
}
