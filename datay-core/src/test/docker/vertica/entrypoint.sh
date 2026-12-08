#!/bin/bash
# 在 opentext/vertica-k8s 镜像内以单节点方式启动 Vertica。
#
# 该镜像本身是给 VerticaDB Operator 使用的，已经通过 install_vertica --license CE
# 完成软件安装并预置了 SSH 密钥，但不会自动创建数据库。本脚本补齐 Operator 的
# 初始化动作：启动 sshd -> 初始化数据目录 -> 创建/启动数据库 -> 保持容器运行。
set -euo pipefail

DB_NAME="${VERTICA_DB_NAME:-VMart}"
DB_USER="${VERTICA_DB_USER:-dbadmin}"
DB_PASSWORD="${VERTICA_DB_PASSWORD:-Datay123456}"
DB_HOME="${VERTICA_DB_HOME:-/home/${DB_USER}}"

log() {
  echo "[vertica-entrypoint] $*"
}

# s6-overlay 的默认入口会启动 sshd；这里直接覆盖 entrypoint，需要手动拉起 sshd。
# admintools create_db 依赖本机 SSH 免密访问。
log "starting sshd"
sudo mkdir -p /run/sshd
sudo ssh-keygen -q -A || true
sudo /usr/sbin/sshd

log "preparing ssh client config"
mkdir -p "${DB_HOME}/.ssh"
chmod 700 "${DB_HOME}/.ssh"
touch "${DB_HOME}/.ssh/authorized_keys" "${DB_HOME}/.ssh/id_rsa" "${DB_HOME}/.ssh/id_rsa.pub"
chmod 600 "${DB_HOME}/.ssh/authorized_keys" "${DB_HOME}/.ssh/id_rsa"
chmod 644 "${DB_HOME}/.ssh/id_rsa.pub"
cat > "${DB_HOME}/.ssh/config" <<'EOF'
Host *
  StrictHostKeyChecking no
  UserKnownHostsFile /dev/null
  LogLevel ERROR
EOF
chmod 600 "${DB_HOME}/.ssh/config"

ADMINTOOLS="/opt/vertica/bin/admintools"
CONFIG_DIR="/opt/vertica/config"
PERSIST_CONFIG="${DB_HOME}/config"

# admintools 的数据库注册信息保存在 /opt/vertica/config/admintools.conf。
# 容器重建后 /opt/vertica 会恢复成镜像内容，因此把配置目录持久化到数据卷并软链回去，
# 否则重启后 admintools 找不到已创建的数据库。
if [ ! -f "${PERSIST_CONFIG}/admintools.conf" ]; then
  log "persisting vertica config to ${PERSIST_CONFIG}"
  mkdir -p "${PERSIST_CONFIG}"
  cp -a "${CONFIG_DIR}/." "${PERSIST_CONFIG}/"
  chown -R "$(id -u):$(id -g)" "${PERSIST_CONFIG}"
fi
if [ ! -L "${CONFIG_DIR}" ]; then
  rm -rf "${CONFIG_DIR}"
  ln -s "${PERSIST_CONFIG}" "${CONFIG_DIR}"
fi

# create_db 通过 SSH 在节点上拉起 vertica 进程，给 sshd 一点启动时间。
sleep 2

if [ -d "${DB_HOME}/${DB_NAME}" ]; then
  log "database ${DB_NAME} already exists, starting it"
  "${ADMINTOOLS}" -t start_db -d "${DB_NAME}" --noprompts
else
  log "creating database ${DB_NAME}"
  "${ADMINTOOLS}" -t create_db \
    --skip-fs-checks \
    -s localhost \
    -d "${DB_NAME}" \
    -p "${DB_PASSWORD}" \
    --data_path="${DB_HOME}" \
    --catalog_path="${DB_HOME}"
fi

log "database ${DB_NAME} is ready on port 5433"

# 容器的 PID 1 需要保持运行；收到停止信号时优雅关闭数据库。
shutdown() {
  log "stopping database ${DB_NAME}"
  "${ADMINTOOLS}" -t stop_db -d "${DB_NAME}" -i --noprompts || true
  exit 0
}
trap shutdown SIGTERM SIGINT

while true; do
  sleep 3600
done
