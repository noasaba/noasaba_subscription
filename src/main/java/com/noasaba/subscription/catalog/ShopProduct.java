package com.noasaba.subscription.catalog;

import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.List;

/** One-time item product. The ItemStack is the exact Bukkit-serialized server item. */
public record ShopProduct(String id, String itemId, String category, String name, List<String> description,
                          BigDecimal price, String billingProvider, int quantity, int order, String revision,
                          ItemStack item) {
    public ShopProduct {
        price = price.stripTrailingZeros();
        description = List.copyOf(description);
        item = item.clone();
    }
    public ShopProduct(String id,String itemId,String category,String name,List<String> description,
                       int price,String billingProvider,int quantity,int order,String revision,ItemStack item){
        this(id,itemId,category,name,description,BigDecimal.valueOf(price),billingProvider,quantity,order,revision,item);
    }
    @Override public ItemStack item() { return item.clone(); }
}
