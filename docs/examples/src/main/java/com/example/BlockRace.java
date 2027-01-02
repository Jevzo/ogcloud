package com.example;

import io.ogwars.cloud.examples.api.Mode;
import io.ogwars.cloud.examples.api.Network;
import io.ogwars.cloud.examples.api.Person;
import io.ogwars.cloud.examples.api.Round;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.plugin.java.JavaPlugin;

public final class BlockRace extends JavaPlugin {
    private Network network;

    //#region start
    @Override
    public void onEnable() {
        network = getServer().getServicesManager().load(Network.class);
        if (network == null) throw new IllegalStateException("The Network plugin did not start");
        // The first stat decides the leaderboard.
        network.getStats().register(new Mode("block-race", "Block Race").stat("wins", "Wins").stat("blocks", "Blocks"));
    }
    //#endregion

    //#region end
    /** Once per round, with the blocks each player broke in it. */
    void roundOver(UUID winner, Map<UUID, Integer> blocks) {
        Round round = new Round("block-race").count(winner, "wins", 1).earn(winner, 50);
        blocks.forEach((player, broken) -> round.count(player, "blocks", broken).earn(player, broken / 10));
        network.getStats().finish(round).exceptionally(error -> {
            getSLF4JLogger().warn("A round was not saved", error);
            return null;
        });
    }
    //#endregion

    //#region team
    /** Calls back with everybody who plays together with this player. */
    void withTeamOf(UUID player, Consumer<List<UUID>> next) {
        network.getParties().of(player).thenAccept(party -> {
            List<UUID> team = party.map(it -> it.getMembers().stream().map(Person::getId).toList())
                    .orElse(List.of(player));
            getServer().getScheduler().runTask(this, () -> next.accept(team));
        });
    }
    //#endregion
}
