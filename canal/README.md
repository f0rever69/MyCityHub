# Canal shop cache synchronization

This setup follows the [Canal QuickStart](https://github.com/alibaba/canal/wiki/QuickStart) deployer layout. It uses a locally installed Canal Deployer 1.1.8 by default and subscribes only to `dingping.tb_shop`.

## MySQL prerequisites

Canal reads the MySQL binlog over TCP. Enable ROW binlogging and use a unique server ID. The local project database already uses these settings. Create a dedicated user with the required privileges:

```sql
CREATE USER IF NOT EXISTS 'canal'@'127.0.0.1' IDENTIFIED BY 'canal';
GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'canal'@'127.0.0.1';
GRANT SELECT ON dingping.* TO 'canal'@'127.0.0.1';
GRANT SELECT ON performance_schema.* TO 'canal'@'127.0.0.1';
FLUSH PRIVILEGES;
```

For a remote Canal host, replace `127.0.0.1` with its fixed source address and restrict firewall access to that host. Keep the MySQL password out of source control.

## Configure and start

The repository scripts write the destination configuration into the official Deployer directory. The first command takes the MySQL Canal user's password explicitly:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File canal/configure.ps1 `
  -CanalHome E:\canal_deployer -MySqlPassword canal -CanalClientPassword canal

powershell -NoProfile -ExecutionPolicy Bypass -File canal/start.ps1 `
  -CanalHome E:\canal_deployer -JavaPath D:\jdk17\bin\java.exe
```

The server's TCP client authentication uses user `canal`; the script stores the double-SHA1 hex digest required by the Canal TCP protocol. The client password defaults to `canal`, matching `src/main/resources/application.yaml`. Enable the project listener when starting the app:

```powershell
mvn spring-boot:run "-Dspring-boot.run.arguments=--canal.enabled=true"
```

Canal's TCP protocol listens on `11111`. Its configuration and destination state remain under the Canal Deployer home; runtime process output is written to `.runtime/canal/`.

## Status and stop

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File canal/status.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File canal/stop.ps1
```

Use `deploy/redis-cluster/start-cluster.ps1` to start the project's local Redis Cluster. The listener is disabled by default so the application can still run without Canal.
