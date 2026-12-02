package com.algaworks.algashop.product.catalog.domain.model.product;

import com.algaworks.algashop.product.catalog.domain.model.DomainException;
import com.algaworks.algashop.product.catalog.domain.model.IdGenerator;
import com.algaworks.algashop.product.catalog.domain.model.category.Category;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.annotation.*;
import org.springframework.data.domain.AbstractAggregateRoot;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.index.TextIndexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.TextScore;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.*;

@Document(collection = "products")
@Getter
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
@NoArgsConstructor
@CompoundIndexes({
        /*
            There are two ways to do this.
            One is to use the 'pidx' prefix, in which case you don't need to use 'category._id', only 'category.id'.
            Otherwise, if you use the 'idx' prefix, you need to use 'category._id'.
        */
        @CompoundIndex(name = "pidx_product_by_category_enabled_salePrice", def = "{'category.id' : 1, 'enabled': 1, 'salePrice': 1}"),
        @CompoundIndex(name = "idx_product_by_category_enabled_addedAt", def = "{'category._id' : 1, 'enabled': 1, 'addedAt': -1}")
})
public class Product extends AbstractAggregateRoot<Product> {

    @Id
    @EqualsAndHashCode.Include
    private UUID id;

    @TextIndexed(weight = 1)
    private String name;

    @Indexed(name = "idx_product_by_brand")
    private String brand;

    @TextIndexed(weight = 5)
    private String description;

    private Integer quantityInStock = 0;

    private Boolean enabled;

    private BigDecimal regularPrice;

    private BigDecimal salePrice;

    @Version
    private Long version;

    @CreatedDate
    private OffsetDateTime addedAt;

    @LastModifiedDate
    private OffsetDateTime updatedAt;

    @CreatedBy
    private UUID createdByUserId;

    @LastModifiedBy
    private UUID lastModifiedByUserId;

//    @DBRef
//    @Indexed(name = "idx_product_by_category")
//    @DocumentReference
//    @Field(name = "categoryId")
//    private Category category;
//    private UUID categoryId;

    private ProductCategory category;

    private Integer discountPercentageRounded;

    @TextScore
    private Float score;

    private Image mainImage;

    private Set<Image> images = new HashSet<>();

    @Builder
    public Product(String name, String brand, String description,
                   Boolean enabled, BigDecimal regularPrice, BigDecimal salePrice, Category category) {
        this.setId(IdGenerator.generateTimeBasedUUID());
        this.setName(name);
        this.setBrand(brand);
        this.setDescription(description);
        this.setEnabled(enabled);
        this.setRegularPrice(regularPrice);
        this.setSalePrice(salePrice);
        this.setCategory(category);

        this.registerProductAddedEvent();
    }

    public void setName(String name) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException();
        }
        this.name = name;
    }

    public void setBrand(String brand) {
        if (StringUtils.isBlank(brand)) {
            throw new IllegalArgumentException();
        }
        this.brand = brand;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public void setEnabled(Boolean enabled) {
        Objects.requireNonNull(enabled);
        Boolean wasEnabled = this.enabled;
        this.enabled = enabled;

        if (Boolean.TRUE.equals(wasEnabled) && Boolean.FALSE.equals(enabled)) {
            this.registerProductDelistedEvent();
        }

        if (Boolean.FALSE.equals(wasEnabled) && Boolean.TRUE.equals(enabled)) {
            this.registerProductListedEvent();
        }
    }

    public void setCategory(Category category) {
        Objects.requireNonNull(category);
        this.category = ProductCategory.of(category);
//        #Version 2
//        this.categoryId = category.getId();
//        #Version 1
//        this.category = category;
    }

    public void disable() {
        this.setEnabled(false);
    }

    public void enable() {
        this.setEnabled(true);
    }

    public boolean isInStock() {
        return this.getQuantityInStock() != null && this.getQuantityInStock() > 0;
    }

    public boolean getHasDiscount() {
        return getDiscountPercentageRounded() != null && getDiscountPercentageRounded() > 0;
    }

    public Set<Image> getImages() {
        return Collections.unmodifiableSet(this.images);
    }

    public Optional<Image> getImage(UUID imageId) {
        Objects.requireNonNull(imageId);
        return this.images.stream().filter(image -> image.getId().equals(imageId)).findFirst();
    }

    public UUID addImage(String nameImage) {
        Objects.requireNonNull(images);
        Image image = new Image(nameImage);
        this.images.add(image);

        if (this.mainImage == null) {
            this.setMainImage(image);
        }

        return image.getId();
    }

    public void changeMainImage(UUID imageId) {
        Objects.requireNonNull(imageId);
        Image image = fingImageById(imageId);
        setMainImage(image);
    }

    public void removeImage(UUID imageId) {
        Objects.requireNonNull(imageId);
        Image image = fingImageById(imageId);
        this.images.remove(image);
        if (image.equals(this.mainImage)) {
            this.setMainImage(this.images.stream().findFirst().orElse(null));
        }
    }

    private Image fingImageById(UUID imageId) {
        return getImage(imageId)
                .orElseThrow(() -> new DomainException(
                        String.format("Image of id %s was not found on product %s", imageId, id)));
    }

    public void changePrice(BigDecimal regularPrice, BigDecimal salePrice) {
        Objects.requireNonNull(regularPrice);
        Objects.requireNonNull(salePrice);

        BigDecimal oldRegularPrice = this.regularPrice;
        BigDecimal oldSalePrice = this.salePrice;

        boolean wasOnSale = getHasDiscount();

        if (regularPrice.compareTo(salePrice) < 0) {
            throw new DomainException("Sale price cannot be greater than regular price");
        }

        setRegularPrice(regularPrice);
        setSalePrice(salePrice);

        if (pricesDidNotChange(oldRegularPrice, oldSalePrice)) {
            return;
        }

        registerPriceChangedEvent(oldRegularPrice, oldSalePrice);

        if (isNewlyOnSale(wasOnSale)) {
            registerProductPlacedOnSaleEvent();
        }
    }

    private boolean pricesDidNotChange(BigDecimal oldRegularPrice, BigDecimal oldSalePrice) {
        return Objects.equals(this.regularPrice, oldRegularPrice)
                && Objects.equals(this.salePrice, oldSalePrice);
    }

    private boolean isNewlyOnSale(boolean wasOnSale) {
        return getHasDiscount() && !wasOnSale;
    }

    private void registerProductDelistedEvent() {
        super.registerEvent(ProductDelistedEvent.builder().productId(this.getId()).build());
    }

    private void registerProductListedEvent() {
        super.registerEvent(ProductListedEvent.builder().productId(this.getId()).build());
    }

    private void registerProductAddedEvent() {
        super.registerEvent(ProductAddedEvent.builder().productId(this.id).build());
    }

    private void registerPriceChangedEvent(BigDecimal oldRegularPrice, BigDecimal oldSalePrice) {
        super.registerEvent(
                ProductPriceChangedEvent.builder()
                        .productId(this.id)
                        .newRegularPrice(this.regularPrice)
                        .newSalePrice(this.salePrice)
                        .oldRegularPrice(oldRegularPrice)
                        .oldSalePrice(oldSalePrice)
                        .build()
        );
    }

    private void registerProductPlacedOnSaleEvent() {
        super.registerEvent(
                ProductPlacedOnSaleEvent.builder()
                        .productId(this.id)
                        .salePrice(this.salePrice)
                        .regularPrice(this.regularPrice)
                        .build()
        );
    }

    private void setId(UUID id) {
        Objects.requireNonNull(id);
        this.id = id;
    }

    private void setQuantityInStock(Integer quantityInStock) {
        Objects.requireNonNull(quantityInStock);
        if (quantityInStock < 0) {
            throw new IllegalArgumentException();
        }
        this.quantityInStock =quantityInStock;
    }

    private void setMainImage(Image mainImage) {
        this.mainImage = mainImage;
    }

    private void calculateDiscountPercentage() {
        if (regularPrice == null || salePrice == null || regularPrice.signum() == 0) {
            discountPercentageRounded = 0;
            return;
        }

        discountPercentageRounded = BigDecimal.ONE
                .subtract(salePrice.divide(regularPrice, 4, RoundingMode.HALF_UP))
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP)
                .intValue();
    }

    private void setRegularPrice(BigDecimal regularPrice) {
        Objects.requireNonNull(regularPrice);
        if (regularPrice.signum() == -1) {
            throw new IllegalArgumentException();
        }

        this.regularPrice = regularPrice;
        this.calculateDiscountPercentage();
    }

    private void setSalePrice(BigDecimal salePrice) {
        Objects.requireNonNull(salePrice);
        if (salePrice.signum() == -1) {
            throw new IllegalArgumentException();
        }

        this.salePrice = salePrice;
        this.calculateDiscountPercentage();
    }

    public boolean hasQuantity(int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException();
        }
        return this.getQuantityInStock() != null && this.getQuantityInStock() >= quantity;
    }
}