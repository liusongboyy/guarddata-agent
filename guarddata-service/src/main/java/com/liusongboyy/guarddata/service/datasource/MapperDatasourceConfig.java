package com.liusongboyy.guarddata.service.datasource;

import com.liusongboyy.guarddata.engine.datasource.DatasourceConfigSource;
import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 让 engine 通过 Mapper 读数据源配置。
 *
 * <p>engine 不带 MyBatis（见 engine 模块 pom 的说明），所以它定义
 * {@link DatasourceConfigSource} 这个端口，由 service 层提供实现。
 *
 * <p>这一层薄得几乎没干什么事，但它换来了 engine 的两个能力：
 * 单测不碰数据库、CLI 能独立跑阈值校准。那两件事的分量远超过这个类的行数。
 */
@Component
public class MapperDatasourceConfig implements DatasourceConfigSource {

    private final DatasourceMapper mapper;

    public MapperDatasourceConfig(DatasourceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<DatasourceDef> enabledDatasources() {
        return mapper.selectEnabled();
    }

    @Override
    public String encryptedPassword(long datasourceId) {
        return mapper.selectPasswordEnc(datasourceId);
    }
}
