package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.domain.ShopOrderState;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class ShopCommand implements CommandExecutor {
    private final SubscriptionPlugin plugin;
    public ShopCommand(SubscriptionPlugin plugin){this.plugin=plugin;}
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        if(args.length==0){if(sender instanceof Player player)plugin.shopGui().open(player);else sender.sendMessage("/shop admin reload|inspect <order-id>|resolve <order-id> <outcome> (capture requires a player holding an item)");return true;}
        if(args[0].equalsIgnoreCase("history")||args[0].equalsIgnoreCase("orders")){
            if(!(sender instanceof Player player)){sender.sendMessage("Player command only");return true;}
            plugin.shopGui().openHistory(player);return true;
        }
        if(args[0].equalsIgnoreCase("search")&&sender instanceof Player player){
            if(args.length<2){sender.sendMessage("/shop search <item name>");return true;}
            plugin.shopGui().search(player,String.join(" ",java.util.Arrays.copyOfRange(args,1,args.length)));return true;
        }
        if(args[0].equalsIgnoreCase("claim")&&sender instanceof Player player){
            plugin.shopService().pendingDeliveries(player.getUniqueId()).whenComplete((orders,error)->org.bukkit.Bukkit.getScheduler().runTask(plugin,()->{
                if(error!=null){player.sendMessage(ChatColor.RED+"注文を確認できませんでした");return;}
                if(orders.isEmpty()){player.sendMessage(ChatColor.GRAY+"配送待ちの注文はありません");return;}
                player.sendMessage(ChatColor.YELLOW+"最も古い注文の配送を試します。受取が完了したら /shop claim を繰り返してください。");
                plugin.deliverShopOrder(player,orders.getFirst().orderId());
            }));return true;
        }
        if(args[0].equalsIgnoreCase("admin")&&sender.hasPermission("noasaba.subscription.admin")){
            if(args.length==2&&args[1].equalsIgnoreCase("edit")&&sender instanceof Player player){plugin.shopAdminGui().open(player);return true;}
            if(args.length==2&&args[1].equalsIgnoreCase("reload")){sender.sendMessage(plugin.reloadShopCatalog()?ChatColor.GREEN+"Shop catalog reloaded":ChatColor.RED+"Shop catalog reload failed");return true;}
            if(args.length==3&&args[1].equalsIgnoreCase("inspect")){plugin.shopService().get(args[2]).thenCombine(plugin.shopService().events(args[2]),java.util.AbstractMap.SimpleImmutableEntry::new).whenComplete((result,e)->org.bukkit.Bukkit.getScheduler().runTask(plugin,()->{
                if(e!=null){sender.sendMessage(ChatColor.RED+"Order not found or unreadable: "+args[2]);return;}
                var o=result.getKey();sender.sendMessage("order="+o.orderId()+" player="+o.playerId()+" product="+o.productId()+" amount="+plugin.shopService().formatAmount(o.billingProvider(),o.price())+" provider="+o.billingProvider()+" state="+o.state()+" error="+o.errorCode());
                for(var event:result.getValue())sender.sendMessage("#"+event.eventId()+" "+event.eventType()+" actor="+event.actorName()+" "+event.fromState()+" -> "+event.toState()+" reason="+event.reason()+" at="+event.createdAt());
            }));return true;}
            if(args.length>=5&&args[1].equalsIgnoreCase("resolve")){
                java.util.UUID actorId=sender instanceof Player player?player.getUniqueId():null;
                String evidence=String.join(" ",java.util.Arrays.copyOfRange(args,4,args.length));
                plugin.shopService().resolveManual(args[2],args[3],actorId,sender.getName(),evidence).whenComplete((o,e)->org.bukkit.Bukkit.getScheduler().runTask(plugin,()->sender.sendMessage(e==null
                    ?ChatColor.GREEN+"Order "+o.orderId()+" resolved as "+o.state()+(o.state()==ShopOrderState.DELIVERY_PENDING?"; player may now use /shop claim":"")
                    :ChatColor.RED+"Order resolution rejected: "+(e.getCause()==null?e.getMessage():e.getCause().getMessage()))));return true;
            }
            if((args.length==3||args.length==4)&&args[1].equalsIgnoreCase("capture")&&sender instanceof Player player){
                boolean replace=args.length==4&&args[3].equalsIgnoreCase("--replace");
                if(args.length==4&&!replace){sender.sendMessage(ChatColor.RED+"オプションは --replace のみ利用できます");return true;}
                plugin.captureShopItem(player,args[2],replace);return true;
            }
            sender.sendMessage("/shop admin edit | capture <item-id> [--replace] | reload | inspect <order-id> | resolve <order-id> <not-charged|charged-delivered|charged-undelivered> <provider/inventory evidence>");return true;
        }
        sender.sendMessage("/shop [history|claim|search <item name>]");return true;
    }
}
