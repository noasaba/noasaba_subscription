package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import org.bukkit.command.*;
import org.bukkit.entity.Player;

public final class SubscriptionCommand implements CommandExecutor {
    private final SubscriptionPlugin plugin;
    public SubscriptionCommand(SubscriptionPlugin plugin){this.plugin=plugin;}
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(args.length==0){ if(sender instanceof Player p)plugin.gui().open(p); else sender.sendMessage("/sub admin status|doctor"); return true; }
        if(args[0].equalsIgnoreCase("status")){ if(sender instanceof Player p)plugin.showStatus(p); else sender.sendMessage("Player status requires admin inspect"); return true; }
        if(args[0].equalsIgnoreCase("auto") && sender instanceof Player p && args.length==2 && (args[1].equalsIgnoreCase("on")||args[1].equalsIgnoreCase("off"))) { plugin.setAuto(p,args[1].equalsIgnoreCase("on")); return true; }
        if(args[0].equalsIgnoreCase("renew") && sender instanceof Player p) { plugin.gui().open(p); return true; }
        if(args[0].equalsIgnoreCase("homes") && sender instanceof Player p && plugin.homeAccess()!=null) {
            if(args.length==1) plugin.homeAccess().list(p).whenComplete((message,error)->org.bukkit.Bukkit.getScheduler().runTask(plugin,()->p.sendMessage(error==null?message:"Home情報を読み込み中です。数秒後に再試行してください。")));
            else plugin.homeAccess().select(p,String.join(" ",java.util.Arrays.copyOfRange(args,1,args.length))).whenComplete((message,error)->org.bukkit.Bukkit.getScheduler().runTask(plugin,()->p.sendMessage(error==null?message:"Home選択を保存できませんでした。")));
            return true;
        }
        if(args[0].equalsIgnoreCase("reload") && sender.hasPermission("noasaba.subscription.reload")){sender.sendMessage(plugin.reloadPluginConfig()?plugin.message("catalog-reloaded","Product catalog reloaded."):plugin.message("catalog-reload-failed","Reload failed; previous catalog retained"));return true;}
        if(args[0].equalsIgnoreCase("admin") && sender.hasPermission("noasaba.subscription.admin")){
            if(args.length<2){sender.sendMessage("/sub admin plans|status|doctor|inspect|reconcile|extend|expire|resolve-payment <operation-id> <not-charged|charged> <provider evidence>");return true;}
            if(args.length==2&&args[1].equalsIgnoreCase("plans")&&sender instanceof Player player){plugin.homePlanAdminGui().open(player);return true;}
            if(args.length>=3 && args[1].equalsIgnoreCase("reconcile")){plugin.reconcile(plugin.getServer().getOfflinePlayer(args[2]).getUniqueId()); sender.sendMessage("Reconciliation queued");return true;}
            if(args.length>=3 && args[1].equalsIgnoreCase("inspect")){plugin.inspect(sender,args[2]);return true;}
            if(args.length>=5&&args[1].equalsIgnoreCase("resolve-payment")){
                java.util.UUID actorId=sender instanceof Player player?player.getUniqueId():null;
                String evidence=String.join(" ",java.util.Arrays.copyOfRange(args,4,args.length));
                plugin.adminAction(sender,plugin.service().adminResolveAmbiguousPayment(args[2],args[3],actorId,sender.getName(),evidence));return true;
            }
            if(args[1].equalsIgnoreCase("status")){plugin.adminStatus(sender);return true;}
            if(args[1].equalsIgnoreCase("doctor")){plugin.doctor(sender);return true;}
            if(args.length>=3 && args[1].equalsIgnoreCase("expire")){plugin.adminAction(sender,plugin.service().adminExpire(plugin.getServer().getOfflinePlayer(args[2]).getUniqueId()));return true;}
            if(args.length>=4 && args[1].equalsIgnoreCase("extend")){try{int days=Integer.parseInt(args[3]);plugin.adminAction(sender,plugin.service().adminExtend(plugin.getServer().getOfflinePlayer(args[2]).getUniqueId(),days,plugin.maxPrepaidDays()));}catch(NumberFormatException e){sender.sendMessage("Days must be a number");}return true;}
            sender.sendMessage("/sub admin plans | status|doctor|inspect|reconcile|extend|expire <player> [days] | resolve-payment <operation-id> <not-charged|charged> <provider evidence>");return true;
        }
        sender.sendMessage("/sub [status|homes [Home名]|auto on|off|renew|reload]"); return true;
    }
}
