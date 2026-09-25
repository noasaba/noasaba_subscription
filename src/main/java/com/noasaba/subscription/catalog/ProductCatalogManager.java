package com.noasaba.subscription.catalog;

import org.bukkit.configuration.InvalidConfigurationException;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/** Parses off to the side and swaps one complete immutable catalog snapshot. */
public final class ProductCatalogManager {
    private final ProductCatalogLoader loader;
    private final AtomicReference<ProductCatalog> current = new AtomicReference<>(ProductCatalog.empty());
    public ProductCatalogManager(ProductCatalogLoader loader){this.loader=loader;}
    public ProductCatalog current(){return current.get();}
    public ProductCatalog reload(File file) throws IOException, InvalidConfigurationException {
        ProductCatalog replacement=loader.load(file);
        current.set(replacement);
        return replacement;
    }
    public void install(ProductCatalog catalog){current.set(catalog);}
}
