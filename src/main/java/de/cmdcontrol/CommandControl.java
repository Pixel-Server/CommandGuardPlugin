package de.cmdcontrol;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public final class CommandControl extends JavaPlugin implements Listener {

    private static final String EVERYONE = "everyone";
    private static final String ALL = "*";
    private static final Set<String> NEVER_FOR_EVERYONE = Set.of("op", "deop", "stop");

    private final Map<UUID, PermissionAttachment> attachments = new HashMap<>();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getOnlinePlayers().forEach(this::apply);
    }

    @Override
    public void onDisable() {
        attachments.forEach((id, attachment) -> attachment.remove());
        attachments.clear();
    }

    // ---------- /cmd ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.isOp() && !(sender instanceof org.bukkit.command.ConsoleCommandSender)) {
            error(sender, "Nur OPs dürfen das.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            list(sender);
            return true;
        }
        if (args.length != 3) return false;

        String action = args[0].toLowerCase(Locale.ROOT);
        if (!List.of("allow", "deny", "reset").contains(action)) return false;

        String target = EVERYONE;
        String targetName = EVERYONE;
        if (!args[1].equalsIgnoreCase(EVERYONE)) {
            OfflinePlayer player = Bukkit.getOfflinePlayer(args[1]);
            target = player.getUniqueId().toString();
            targetName = args[1];
        }

        String name = args[2].startsWith("/") ? args[2].substring(1) : args[2];
        name = name.toLowerCase(Locale.ROOT);
        Command found = null;
        if (!name.equals(ALL)) {
            found = Bukkit.getCommandMap().getCommand(name);
            if (found != null) name = found.getName().toLowerCase(Locale.ROOT);
            else if (!action.equals("reset")) {
                error(sender, "Den Befehl /" + name + " gibt es nicht.");
                return true;
            }
        }

        if (action.equals("allow")) {
            if (name.equals(ALL)) {
                error(sender, "allow * geht nicht, sonst hätte der Spieler praktisch OP-Rechte.");
                return true;
            }
            if (name.equals("cmd") || (target.equals(EVERYONE) && NEVER_FOR_EVERYONE.contains(name))) {
                error(sender, "/" + name + " kann so nicht freigegeben werden.");
                return true;
            }
        }

        String path = "rules." + target + ".commands." + name;
        if (action.equals("reset")) {
            getConfig().set(path, null);
        } else {
            getConfig().set("rules." + target + ".name", targetName);
            getConfig().set(path, action.equals("allow"));
        }
        saveConfig();
        Bukkit.getOnlinePlayers().forEach(this::apply);

        ok(sender, action + ": " + targetName + " -> /" + name);
        if (action.equals("allow") && permissionsOf(found).isEmpty()) {
            error(sender, "Hinweis: /" + name + " hat keine eigene Permission. Falls das Plugin intern "
                    + "auf OP prüft, klappt die Freigabe nicht.");
        }
        return true;
    }

    private void list(CommandSender sender) {
        ConfigurationSection rules = getConfig().getConfigurationSection("rules");
        boolean empty = true;
        if (rules != null) {
            for (String target : rules.getKeys(false)) {
                ConfigurationSection commands = rules.getConfigurationSection(target + ".commands");
                if (commands == null) continue;
                for (String name : commands.getKeys(false)) {
                    ok(sender, rules.getString(target + ".name", target) + ": /" + name + " = "
                            + (commands.getBoolean(name) ? "allow" : "deny"));
                    empty = false;
                }
            }
        }
        if (empty) ok(sender, "Noch keine Regeln.");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(List.of("allow", "deny", "reset", "list"));
        } else if (args.length == 2) {
            options.add(EVERYONE);
            Bukkit.getOnlinePlayers().forEach(p -> options.add(p.getName()));
        } else if (args.length == 3) {
            Bukkit.getCommandMap().getKnownCommands().keySet().stream()
                    .filter(k -> !k.contains(":")).forEach(options::add);
            options.add(ALL);
        }
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(typed)).sorted().toList();
    }

    // ---------- Regeln ----------

    /** TRUE = erlaubt, FALSE = verboten, null = keine Regel. Spielerregel geht vor everyone. */
    private Boolean rule(Player player, String name) {
        for (String target : List.of(player.getUniqueId().toString(), EVERYONE)) {
            ConfigurationSection commands = getConfig().getConfigurationSection("rules." + target + ".commands");
            if (commands == null) continue;
            if (commands.isBoolean(name)) return commands.getBoolean(name);
            if (commands.isBoolean(ALL)) return commands.getBoolean(ALL);
        }
        return null;
    }

    private String resolve(String label) {
        label = label.toLowerCase(Locale.ROOT);
        Command command = Bukkit.getCommandMap().getCommand(label);
        return command != null ? command.getName().toLowerCase(Locale.ROOT)
                : label.substring(label.indexOf(':') + 1);
    }

    private List<String> permissionsOf(Command command) {
        if (command == null || command.getPermission() == null) return List.of();
        return Arrays.stream(command.getPermission().split(";")).filter(p -> !p.isBlank()).toList();
    }

    private void apply(Player player) {
        PermissionAttachment old = attachments.remove(player.getUniqueId());
        if (old != null) old.remove();

        PermissionAttachment attachment = player.addAttachment(this);
        for (String target : List.of(EVERYONE, player.getUniqueId().toString())) {
            ConfigurationSection commands = getConfig().getConfigurationSection("rules." + target + ".commands");
            if (commands == null) continue;
            for (String name : commands.getKeys(false)) {
                if (!Boolean.TRUE.equals(rule(player, name))) continue;
                permissionsOf(Bukkit.getCommandMap().getCommand(name))
                        .forEach(p -> attachment.setPermission(p, true));
            }
        }
        attachments.put(player.getUniqueId(), attachment);
        player.updateCommands();
    }

    // ---------- Events ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        apply(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        PermissionAttachment attachment = attachments.remove(event.getPlayer().getUniqueId());
        if (attachment != null) attachment.remove();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommandUse(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (player.isOp()) return;
        String label = event.getMessage().substring(1).split(" ", 2)[0];
        if (Boolean.FALSE.equals(rule(player, resolve(label)))) {
            event.setCancelled(true);
            error(player, "Du darfst diesen Befehl nicht benutzen.");
        }
    }

    @EventHandler
    public void onCommandList(PlayerCommandSendEvent event) {
        Player player = event.getPlayer();
        if (player.isOp()) return;
        event.getCommands().removeIf(label -> Boolean.FALSE.equals(rule(player, resolve(label))));
    }

    private void ok(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.GREEN));
    }

    private void error(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.RED));
    }
}
