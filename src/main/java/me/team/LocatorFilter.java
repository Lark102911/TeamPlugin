package me.team;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 로케이터 바 패킷을 걸러서 같은 팀만 보이게 함 */
class LocatorFilter {

    private static final String NAME = "teamplugin_locator";
    private final TeamPlugin plugin;

    LocatorFilter(TeamPlugin plugin) {
        this.plugin = plugin;
    }

    void inject(Player player) {
        UUID viewer = player.getUniqueId();
        ChannelPipeline pipeline = pipeline(player);
        if (pipeline.get(NAME) != null) pipeline.remove(NAME);
        pipeline.addBefore("packet_handler", NAME, new ChannelDuplexHandler() {
            private final Set<UUID> shown = new HashSet<>(); // 이 사람 화면에 떠 있는 점

            @Override
            public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                if (msg instanceof ClientboundTrackedWaypointPacket packet) {
                    UUID target = packet.waypoint().id().left().orElse(null);
                    if (target != null && plugin.online.contains(target)) {
                        Object operation = packet.operation();
                        String op = ((Enum<?>) operation).name();
                        if (op.equals("TRACK")) {
                            if (!plugin.sameTeam(viewer, target)) { promise.setSuccess(); return; }
                            shown.add(target);
                        } else if (op.equals("UPDATE")) {
                            // 안 띄운 점을 갱신하면 클라이언트 오류가 나므로 막음
                            if (!shown.contains(target)) { promise.setSuccess(); return; }
                        } else {
                            shown.remove(target);
                        }
                    }
                }
                super.write(ctx, msg, promise);
            }
        });
    }

    void remove(Player player) {
        ChannelPipeline pipeline = pipeline(player);
        if (pipeline.get(NAME) != null) pipeline.remove(NAME);
    }

    /** 팀이 바뀌면 점을 전부 지웠다가 다시 보냄 */
    void refresh() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            ServerPlayer handle = ((CraftPlayer) p).getHandle();
            ServerLevel level = ((CraftWorld) p.getWorld()).getHandle();
            level.getWaypointManager().removePlayer(handle);
            level.getWaypointManager().addPlayer(handle);
        }
    }

    private ChannelPipeline pipeline(Player player) {
        return ((CraftPlayer) player).getHandle().connection.connection.channel.pipeline();
    }
}
