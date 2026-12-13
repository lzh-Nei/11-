# Kafka 本地部署与排障（Windows / KRaft 单节点）

> 配套 `start-kafka.bat`。本文记录实测可用的启动方式与两个 Windows 专属坑。

## 1. 版本与模式

- Apache Kafka **3.7.2**（`kafka_2.13-3.7.2.tgz`）
- **KRaft 模式**（`process.roles=broker,controller`），单节点同时承担 broker 与 controller，**不需要 ZooKeeper**
- 解压目录：`C:\aies-runtime\kafka\kafka_2.13-3.7.2`
- 配置文件：`config/kraft/server.properties`
- 数据目录：`log.dirs=C:/aies-runtime/kafka/data`

关键配置项：

```properties
process.roles=broker,controller
node.id=1
controller.quorum.voters=1@localhost:9093
listeners=PLAINTEXT://:9092,CONTROLLER://:9093
advertised.listeners=PLAINTEXT://localhost:9092
log.dirs=C:/aies-runtime/kafka/data
num.partitions=3
offsets.topic.replication.factor=1
```

> 单节点必须把 `offsets.topic.replication.factor`、`transaction.state.log.replication.factor`、
> `transaction.state.log.min.isr` 都设为 1，否则 `__consumer_offsets` 无法创建，消费组提交 offset 会一直失败。

## 2. 首次初始化

```bat
:: 1) 生成 cluster id（只需一次，结果写进 start-kafka.bat）
java -cp "%KAFKA_HOME%\libs\*" kafka.tools.StorageTool random-uuid

:: 2) 格式化存储目录（会写 meta.properties）
java -cp "%KAFKA_HOME%\libs\*" kafka.tools.StorageTool format -t <cluster-id> -c "%KAFKA_HOME%\config\kraft\server.properties"

:: 3) 启动 broker
java -Xmx1G -Xms1G -server -XX:+UseG1GC -Djava.awt.headless=true ^
     -Dkafka.logs.dir=C:/aies-runtime/kafka/logs ^
     "-Dlog4j.configuration=file:%KAFKA_HOME%/config/tools-log4j.properties" ^
     -cp "%KAFKA_HOME%\libs\*" kafka.Kafka "%KAFKA_HOME%\config\kraft\server.properties"
```

`start-kafka.bat` 已把以上逻辑封装，并做了幂等判断：`meta.properties` 已存在就跳过 format，直接启动。

## 3. 坑一：Windows bat「输入行太长」

官方 `bin/windows/kafka-run-class.bat` 会把 `libs/*.jar` 逐个拼进 `%CLASSPATH%`，
Kafka 3.7.2 有一百多个 jar，拼出来的命令行超过 Windows `cmd.exe` 的 8191 字符上限，报：

```
The input line is too long.
```

**绕开方式**：不用官方 bat，直接用 `java -cp "libs/*"`。
JVM 自身支持 classpath 通配符，会把目录下所有 jar 展开，命令行长度只有几十个字符。
`start-kafka.bat` 采用的就是这种写法，已实测可用。

## 4. 坑二：主类名与工具类名

| 用途 | 主类 |
|------|------|
| 启动 Broker | `kafka.Kafka` |
| 生成 cluster id / format | `kafka.tools.StorageTool` |
| 查主题列表（3.7.x） | `org.apache.kafka.tools.TopicCommand` |

老版本里 `kafka.admin.TopicCommand` 已挪包，用旧类名会 `ClassNotFoundException`。

## 5. 验证

```bat
java -cp "%KAFKA_HOME%\libs\*" "-Dlog4j.configuration=file:%KAFKA_HOME%/config/tools-log4j.properties" ^
     org.apache.kafka.tools.TopicCommand --bootstrap-server localhost:9092 --list
```

后端开启 `KAFKA_ENABLED=true` 启动后应能看到：

```
aies.submission.events
aies.submission.events.dlt
```

并可在应用日志里看到 `Kafka 主题初始化完成`、`Kafka事件已发布`、`Kafka事件已消费`。

## 6. 常见问题

| 现象 | 原因 | 处理 |
|------|------|------|
| 后端日志反复 `Connection refused: localhost/127.0.0.1:9092` | 没启动 Kafka 却开了 `KAFKA_ENABLED=true` | 先跑 `start-kafka.bat`，或把开关置回 false |
| `ClusterAuthorizationException` / 主题建不出来 | KRaft 未 format 或 `meta.properties` 的 cluster.id 与 format 时不一致 | 清空 `data/` 后重新 format |
| 消费组一直 rebalance、offset 提交失败 | 单节点下副本因子仍是默认 3 | 按第 1 节把三个复制参数改成 1 |
| 端口 9092 被占用 | 上次进程没退干净 | `netstat -ano \| findstr :9092` 找 PID 后结束 |
| `log4j` 警告刷屏 | 未指定 log4j 配置 | 启动时带 `-Dlog4j.configuration=file:.../tools-log4j.properties` |

## 7. 与后端开关的关系

`start-kafka.bat` 只负责 Broker。后端是否连它，取决于 `aies.kafka.enabled`：

- 默认 `false`：所有 Kafka Bean 不装配，启动不依赖 9092
- `true`：IDEA 运行配置「AIES 启动 (含 Kafka)」已内置该变量，或手动加 `--aies.kafka.enabled=true`

两套状态都验证过：`/api/health` 200、`/actuator/health` UP。
