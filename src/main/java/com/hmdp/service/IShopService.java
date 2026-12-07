package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSearchRequest;
import com.hmdp.entity.Shop;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IShopService extends IService<Shop> {

    Shop getById (Long id);

    Result updateShop(Shop shop);

    Result saveShop(Shop shop);

    Result queryShopByType(Integer typeId, Integer current, Double x, Double y);
    Result searchNearbyShops(ShopSearchRequest request);

    boolean trylock(String Key,String token);

    void unlock(String Key, String token);
}
