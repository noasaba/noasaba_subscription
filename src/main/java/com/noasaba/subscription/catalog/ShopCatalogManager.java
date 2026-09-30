package com.noasaba.subscription.catalog;

import org.bukkit.configuration.InvalidConfigurationException;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

public final class ShopCatalogManager {
    private final ShopCatalogLoader loader;
    private final AtomicReference<ShopCatalog> current = new AtomicReference<>(ShopCatalog.empty());
    public ShopCatalogManager(ShopCatalogLoader loader) { this.loader = loader; }
    public ShopCatalog current() { return current.get(); }
    public ShopCatalog reload(File products, File items) throws IOException, InvalidConfigurationException {
        ShopCatalog replacement = loader.load(products, items); current.set(replacement); return replacement;
    }
    public void install(ShopCatalog catalog) { current.set(catalog); }
}
