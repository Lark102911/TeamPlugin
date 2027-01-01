package me.team;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class TeamPlugin extends JavaPlugin implements Listener {

    private static final NamedTextColor[] COLORS = {
            NamedTextColor.RED, NamedTextColor.BLUE, NamedTextColor.GREEN, NamedTextColor.YELLOW,
            NamedTextColor.LIGHT_PURPLE, NamedTextColor.AQUA, NamedTextColor.GOLD, NamedTextColor.DARK_GREEN
    };

    static class Team {
        final String name;
        final NamedTextColor color;
        UUID leader; // 관리자가 만든 빈 팀은 null
        Team(String name, NamedTextColor color, UUID leader) {
            this.name = name;
            this.color = color;
            this.leader = leader;
        }
    }

    /** 메뉴 구분용. target == null 이면 플레이어 목록 */
    static class Menu implements InventoryHolder {
        final UUID target;
        final Map<Integer, Runnable> buttons = new HashMap<>();
        Inventory inventory;
        Menu(UUID target) { this.target = target; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private final Map<String, Team> teams = new LinkedHashMap<>();
    // 채팅/네트워크 스레드에서도 읽으므로 Concurrent
    private final Map<UUID, Team> memberOf = new ConcurrentHashMap<>();
    final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private LocatorFilter locator;

    @Override
    public void onEnable() {
        load();
        locator = new LocatorFilter(this);
        getServer().getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            online.add(p.getUniqueId());
            locator.inject(p);
        }
        update();
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
            p.playerListName(null);
            locator.remove(p);
        }
        locator.refresh();
    }

    boolean sameTeam(UUID a, UUID b) {
        Team team = memberOf.get(a);
        return team != null && team == memberOf.get(b);
    }

    // ---------- 명령어 ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        if (args.length == 0) openList(p);
        else if (args[0].equals("만들기") && args.length == 2) create(p, args[1]);
        else if (args[0].equals("탈퇴")) leave(p);
        else if (args[0].equals("삭제") && args.length == 2) delete(p, args[1]);
        else msg(p, "/팀, /팀 만들기 <이름>, /팀 탈퇴, /팀 삭제 <이름>", NamedTextColor.YELLOW);
        return true;
    }

    private void create(Player p, String name) {
        if (!name.matches("[가-힣A-Za-z0-9_]{1,12}")) {
            msg(p, "팀 이름은 한글/영어/숫자 12자까지, 띄어쓰기 없이 입력하세요.", NamedTextColor.RED);
            return;
        }
        if (teams.containsKey(name)) { msg(p, "이미 있는 팀 이름입니다.", NamedTextColor.RED); return; }
        boolean hasTeam = memberOf.containsKey(p.getUniqueId());
        if (hasTeam && !p.isOp()) { msg(p, "먼저 /팀 탈퇴 를 하세요.", NamedTextColor.RED); return; }

        Team team = new Team(name, COLORS[teams.size() % COLORS.length], hasTeam ? null : p.getUniqueId());
        teams.put(name, team);
        if (!hasTeam) memberOf.put(p.getUniqueId(), team);
        save();
        update();
        msg(p, name + " 팀을 만들었습니다. /팀 에서 머리를 눌러 팀원을 설정하세요.", NamedTextColor.GREEN);
    }

    private void leave(Player p) {
        if (!memberOf.containsKey(p.getUniqueId())) { msg(p, "팀이 없습니다.", NamedTextColor.RED); return; }
        setTeam(p.getUniqueId(), null);
        msg(p, "팀에서 나갔습니다.", NamedTextColor.YELLOW);
    }

    private void delete(Player p, String name) {
        Team team = teams.get(name);
        if (team == null) { msg(p, "없는 팀입니다.", NamedTextColor.RED); return; }
        if (!canManage(p, team)) { msg(p, "팀장이나 OP만 삭제할 수 있습니다.", NamedTextColor.RED); return; }
        teams.remove(name);
        memberOf.values().removeIf(t -> t == team);
        save();
        update();
        msg(p, name + " 팀을 삭제했습니다.", NamedTextColor.YELLOW);
    }

    private boolean canManage(Player p, Team team) {
        return p.isOp() || p.getUniqueId().equals(team.leader);
    }

    /** team == null 이면 팀에서 뺌 */
    private void setTeam(UUID id, Team team) {
        Team old = memberOf.get(id);
        if (old == team) return;
        if (team == null) memberOf.remove(id);
        else memberOf.put(id, team);

        if (old != null && id.equals(old.leader)) {
            old.leader = memberOf.entrySet().stream()
                    .filter(e -> e.getValue() == old).map(Map.Entry::getKey).findFirst().orElse(null);
            if (old.leader == null) teams.remove(old.name); // 아무도 없으면 삭제
        }
        save();
        update();
    }

    // ---------- 메뉴 ----------

    private void openList(Player viewer) {
        Menu menu = new Menu(null);
        menu.inventory = Bukkit.createInventory(menu, 54, Component.text("플레이어 목록"));
        int slot = 0;
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (slot >= 54) break; // 54명까지 표시
            if (!viewer.canSee(target)) continue;
            menu.inventory.setItem(slot, head(target));
            menu.buttons.put(slot++, () -> openSettings(viewer, target.getUniqueId()));
        }
        viewer.openInventory(menu.inventory);
    }

    private void openSettings(Player viewer, UUID targetId) {
        Player target = Bukkit.getPlayer(targetId);
        if (target == null) { openList(viewer); return; }
        Team current = memberOf.get(targetId);

        Menu menu = new Menu(targetId);
        menu.inventory = Bukkit.createInventory(menu, 54, Component.text(target.getName() + " 팀 설정"));
        menu.inventory.setItem(4, head(target));

        int slot = 9;
        for (Team team : teams.values()) {
            if (slot >= 45) break;
            if (!canManage(viewer, team)) continue;
            // 팀장은 다른 팀 사람을 마음대로 데려올 수 없음
            if (!viewer.isOp() && current != null && current != team) continue;
            menu.inventory.setItem(slot, icon(Material.NAME_TAG, team.name + " 팀에 넣기", team.color));
            menu.buttons.put(slot++, () -> {
                if (teams.get(team.name) == team && canManage(viewer, team)) {
                    setTeam(targetId, team);
                    msg(viewer, target.getName() + " → " + team.name + " 팀", team.color);
                }
                openList(viewer);
            });
        }
        if (slot == 9) {
            menu.inventory.setItem(22, icon(Material.PAPER, "설정할 수 있는 팀이 없습니다", NamedTextColor.GRAY));
        }
        if (current != null && canManage(viewer, current)) {
            menu.inventory.setItem(49, icon(Material.BARRIER, "팀에서 빼기", NamedTextColor.RED));
            menu.buttons.put(49, () -> {
                if (memberOf.get(targetId) == current && canManage(viewer, current)) setTeam(targetId, null);
                openList(viewer);
            });
        }
        menu.inventory.setItem(45, icon(Material.ARROW, "뒤로", NamedTextColor.WHITE));
        menu.buttons.put(45, () -> openList(viewer));
        viewer.openInventory(menu.inventory);
    }

    private ItemStack head(Player target) {
        Team team = memberOf.get(target.getUniqueId());
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        meta.setOwningPlayer(target);
        meta.displayName(name(target).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text(team == null ? "팀 없음" : "팀: " + team.name, NamedTextColor.GRAY)));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack icon(Material type, String text, NamedTextColor color) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(text, color).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    // ---------- 표시 ----------

    private Component name(Player p) {
        Team team = memberOf.get(p.getUniqueId());
        Component name = Component.text(p.getName(), NamedTextColor.WHITE);
        if (team == null) return name;
        return Component.text("[" + team.name + "] ", team.color).append(name);
    }

    private void update() {
        for (Player p : Bukkit.getOnlinePlayers()) p.playerListName(name(p));
        locator.refresh();
    }

    private void msg(Player p, String text, NamedTextColor color) {
        p.sendMessage(Component.text(text, color));
    }

    // ---------- 이벤트 ----------

    @EventHandler
    public void onChat(AsyncChatEvent e) {
        e.renderer((source, displayName, message, viewer) ->
                name(source).append(Component.text(": ", NamedTextColor.GRAY))
                        .append(message.colorIfAbsent(NamedTextColor.WHITE)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        online.add(p.getUniqueId());
        locator.inject(p);
        // 접속 처리가 끝난 뒤에 탭/로케이터 바 갱신
        Bukkit.getScheduler().runTaskLater(this, this::update, 5L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        // 나간 사람의 점이 지워진 뒤에 목록에서 제거
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (Bukkit.getPlayer(id) == null) online.remove(id);
        }, 20L);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        Runnable action = menu.buttons.get(e.getRawSlot());
        // 창 열기는 클릭 이벤트가 끝난 다음 틱에
        if (action != null) Bukkit.getScheduler().runTask(this, action);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    // ---------- 저장 ----------

    private void load() {
        ConfigurationSection root = getConfig().getConfigurationSection("teams");
        if (root == null) return;
        for (String name : root.getKeys(false)) {
            String leader = root.getString(name + ".leader");
            NamedTextColor color = NamedTextColor.NAMES.value(root.getString(name + ".color", "white"));
            Team team = new Team(name, color == null ? NamedTextColor.WHITE : color,
                    leader == null ? null : UUID.fromString(leader));
            teams.put(name, team);
            for (String id : root.getStringList(name + ".members")) memberOf.put(UUID.fromString(id), team);
        }
    }

    private void save() {
        getConfig().set("teams", null);
        for (Team team : teams.values()) {
            String path = "teams." + team.name;
            getConfig().set(path + ".color", NamedTextColor.NAMES.key(team.color));
            getConfig().set(path + ".leader", team.leader == null ? null : team.leader.toString());
            getConfig().set(path + ".members", memberOf.entrySet().stream()
                    .filter(e -> e.getValue() == team).map(e -> e.getKey().toString()).toList());
        }
        saveConfig();
    }
}
