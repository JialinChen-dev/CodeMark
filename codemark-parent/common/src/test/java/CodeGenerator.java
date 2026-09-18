import com.baomidou.mybatisplus.generator.FastAutoGenerator;
import com.baomidou.mybatisplus.generator.config.rules.DateType;
import com.baomidou.mybatisplus.generator.engine.VelocityTemplateEngine;
import com.baomidou.mybatisplus.generator.fill.Column;

import java.util.Arrays;
import java.util.List;

/**
 * 码刻 CodeMark 代码生成器
 * 一次运行生成 3 个数据库对应的 3 个业务服务代码
 *
 * 运行前准备：
 * 1. 已在 MySQL 执行 codemark_init_schema.sql 建好 3 个库和表
 * 2. 修改下方 DB_URL / DB_USERNAME / DB_PASSWORD
 *
 * 注意：本类位于 codemark-common 模块，输出路径用的相对路径 "../codemark-xxx-service"，
 * 因此必须在 codemark-common 模块根目录下运行（IDEA 里直接 run 即可）
 */
public class CodeGenerator {

    private static final String DB_URL      = "jdbc:mysql://localhost:3306/%s?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false";
    private static final String DB_USERNAME = "root";
    private static final String DB_PASSWORD = "1234";
    public static void main(String[] args) {
        // user_db -> 用户服务
        generate(
                "user_db",
                "user-service",
                "com.codemark.user",
                Arrays.asList("sys_user", "sys_user_role")
        );

        // content_db -> 内容服务
        generate(
                "content_db",
                "content-service",
                "com.codemark.content",
                Arrays.asList("content", "tag", "content_tag_rel", "video_meta")
        );

        // interaction_db -> 互动服务
        generate(
                "interaction_db",
                "interaction-service",
                "com.codemark.interaction",
                Arrays.asList("content_like", "content_comment", "danmaku", "notification")
        );

        System.out.println("========== 三个服务代码全部生成完成 ==========");
    }
    /**
     * 生成单个服务的代码
     *
     * @param dbName        数据库名
     * @param moduleName    目标服务模块名（如 codemark-user-service）
     * @param parentPackage 目标服务根包（如 com.codemark.user）
     * @param tables        要生成的表名
     */
    private static void generate(String dbName, String moduleName,
                                 String parentPackage, List<String> tables) {
        String url = String.format(DB_URL, dbName);
        // user.dir 是 codemark-common 模块目录，../ 回到父工程再进入目标服务
        String outputDir = System.getProperty("user.dir") + "/../" + moduleName + "/src/main/java";

        FastAutoGenerator.create(url, DB_USERNAME, DB_PASSWORD)
                // ---------- 全局配置 ----------
                .globalConfig(builder -> builder
                        .author("codemark")
                        .outputDir(outputDir)
                        .dateType(DateType.TIME_PACK)   // 时间字段生成 LocalDateTime
                        .commentDate("yyyy-MM-dd")
                        .disableOpenDir()               // 生成完不自动打开文件夹
                        .enableSpringdoc()              // 用 SpringDoc 注解（匹配 SpringBoot 3，不用 swagger2）
                )
                // ---------- 包配置 ----------
                .packageConfig(builder -> builder
                        .parent(parentPackage)
                        .entity("entity")
                        .mapper("mapper")
                        .service("service")
                        .serviceImpl("service.impl")
                        .controller("controller")
                        .xml("mapper.xml")
                )
                // ---------- 策略配置（核心） ----------
                .strategyConfig(builder -> builder
                        .addInclude(tables)
                        // entity 策略
                        .entityBuilder()
                        .idType(com.baomidou.mybatisplus.annotation.IdType.ASSIGN_ID) // 雪花算法，对应 BIGINT 主键
                        .enableLombok()
                        .enableTableFieldAnnotation()   // 字段上加 @TableField，显式映射下划线列名
                        .addTableFills(                 // 自动填充：配合 MetaObjectHandler 自动写入时间
                                new Column("created_at", com.baomidou.mybatisplus.annotation.FieldFill.INSERT),
                                new Column("updated_at", com.baomidou.mybatisplus.annotation.FieldFill.INSERT_UPDATE)
                        )
                        .build()
                        // mapper 策略
                        .mapperBuilder()
                        .enableBaseResultMap()          // 生成 XML ResultMap，复杂联查时用得上
                        .enableBaseColumnList()         // 生成通用 column 片段
                        .build()
                        // service 策略
                        .serviceBuilder()
                        .formatServiceFileName("%sService")       // UserService 而不是 IUserService
                        .formatServiceImplFileName("%sServiceImpl")
                        .build()
                        // controller 策略
                        .controllerBuilder()
                        .enableRestStyle()              // 生成 @RestController
                        .enableHyphenStyle()            // request mapping 驼峰转连字符（可选）
                        .build()
                )
                // ---------- 模板引擎 ----------
                .templateEngine(new VelocityTemplateEngine())
                .execute();

        System.out.println(">>> " + dbName + " -> " + moduleName + " 生成完成");
    }
}
