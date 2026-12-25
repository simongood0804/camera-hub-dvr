SHELL := /bin/bash

APP_NAME      := CameraHubDvr
PKG           := com.skyworth.car.camerahubdvr
ACTIVITY      := $(PKG)/.MainActivity
APK_DEBUG     := app/build/outputs/apk/debug/app-debug.apk
APK_RELEASE   := app/build/outputs/apk/release/app-release.apk
LOG_TAG       := CameraHubDvr

ADB           ?= adb
GRADLE        ?= ./gradlew
GRADLE_FLAGS  ?= --no-daemon

# 远端产物同步相关（默认值见 scripts/pull_and_push_camerahub.sh）
# PRODUCT 指定远端编译的产品目录（out/target/product/<PRODUCT>）及默认本地缓存目录 artifacts/<PRODUCT>
# 可通过 `make set-product PRODUCT=<name>` 持久化设置，之后 make sync 无需再指定
PRODUCT_FILE  := $(CURDIR)/.sync-product
SAVED_PRODUCT := $(strip $(shell cat '$(PRODUCT_FILE)' 2>/dev/null || true))
PRODUCT       ?= $(if $(SAVED_PRODUCT),$(SAVED_PRODUCT),van233)
# .sync-product 缺失只提示，不报错，继续使用默认/命令行指定值
ifeq ($(wildcard $(PRODUCT_FILE)),)
ifneq ($(filter command line environment,$(origin PRODUCT)),)
else
$(info 提示: 未找到 $(PRODUCT_FILE)，使用默认 PRODUCT=$(PRODUCT)；可通过 make set-product PRODUCT=<产品名> 设置)
endif
endif
SYNC_SCRIPT   := scripts/pull_and_push_camerahub.sh
REMOTE_HOST   ?= guoshun208
REMOTE_ROOT   ?= /home/guoshun/qcom_6125_s1/android
LOCAL_DIR     ?= $(CURDIR)/artifacts/$(PRODUCT)
SYNC_ARGS     ?=

# 兼容 ADB="adb -s <serial>" 的写法：脚本需要独立的 adb 可执行文件和序列号
ADB_BIN       := $(firstword $(ADB))
ANDROID_SERIAL ?= $(if $(filter -s,$(word 2,$(ADB))),$(word 3,$(ADB)),)

SYNC_ENV      := PRODUCT='$(PRODUCT)' REMOTE_HOST='$(REMOTE_HOST)' REMOTE_ROOT='$(REMOTE_ROOT)' \
                 LOCAL_DIR='$(LOCAL_DIR)' ADB='$(ADB_BIN)' \
                 ANDROID_SERIAL='$(ANDROID_SERIAL)'

.PHONY: help debug release build clean install install-release uninstall \
        devices launch stop restart logcat shell \
        sync pull push sync-list sync-reboot set-product show-product

help: ## 显示所有可用目标
	@echo "$(APP_NAME) Makefile 快捷指令："
	@echo ""
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | \
		awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-15s\033[0m %s\n", $$1, $$2}'
	@echo ""
	@echo "常用变量覆盖：make debug GRADLE_FLAGS=\"--no-daemon --info\""
	@echo "              make install ADB=\"adb -s 5063268e\""
	@echo "              make sync REMOTE_HOST=guoshun@10.14.101.208 ANDROID_SERIAL=5063268e"
	@echo "              make set-product PRODUCT=van233 && make sync"
	@echo "当前 PRODUCT: $(PRODUCT)"

debug: ## 编译 Debug APK
	$(GRADLE) $(GRADLE_FLAGS) assembleDebug

release: ## 编译 Release APK（平台签名）
	$(GRADLE) $(GRADLE_FLAGS) assembleRelease

build: debug release ## 编译 Debug + Release

clean: ## 清理构建产物
	$(GRADLE) $(GRADLE_FLAGS) clean

install: debug ## 编译 Debug APK 并 adb install -r 安装
	@test -f "$(APK_DEBUG)" || { echo "APK 不存在: $(APK_DEBUG)"; exit 1; }
	$(ADB) install -r "$(APK_DEBUG)"
	@echo "安装完成：$(PKG)"

install-release: release ## 编译 Release APK 并 adb install -r 安装
	@test -f "$(APK_RELEASE)" || { echo "APK 不存在: $(APK_RELEASE)"; exit 1; }
	$(ADB) install -r "$(APK_RELEASE)"
	@echo "安装完成：$(PKG)"

uninstall: ## 卸载应用
	-$(ADB) uninstall $(PKG)

devices: ## 查看已连接设备
	$(ADB) devices -l

launch: ## 启动应用主界面
	@$(ADB) shell am start -n $(ACTIVITY)

stop: ## 强制停止应用
	@$(ADB) shell am force-stop $(PKG)

restart: stop ## 重启应用
	@sleep 1
	@$(ADB) shell am start -n $(ACTIVITY)

logcat: ## 查看应用相关 logcat（按 Ctrl-C 退出）
	@$(ADB) logcat -v time -s $(LOG_TAG):V camerahub:V

shell: ## 进入设备 shell
	@$(ADB) shell

# ==================== 远端产物拉取 + 推送 ====================

sync: ## 一条命令完成：远端拉取产物并推送到 adb 设备
	@$(SYNC_ENV) $(SYNC_SCRIPT) $(SYNC_ARGS)

pull: ## 仅从远端拉取产物到本地（不推送设备）
	@$(SYNC_ENV) $(SYNC_SCRIPT) --pull-only $(SYNC_ARGS)

push: ## 仅推送本地已拉取的产物到 adb 设备（不连接远端）
	@$(SYNC_ENV) $(SYNC_SCRIPT) --push-only $(SYNC_ARGS)

set-product: ## 持久化设置同步使用的产品名（make set-product PRODUCT=<name>）
	@if [ -z "$(PRODUCT)" ]; then \
		echo "用法: make set-product PRODUCT=<产品名>"; exit 1; \
	fi
	@case "$(PRODUCT)" in */*|.|..) \
		echo "非法产品名: $(PRODUCT)"; exit 1;; \
	esac
	@printf '%s\n' "$(PRODUCT)" > '$(PRODUCT_FILE)'
	@echo "已保存 PRODUCT=$(PRODUCT) 到 $(PRODUCT_FILE)"

show-product: ## 查看当前生效的产品名
	@echo "PRODUCT=$(PRODUCT)（来源: $(if $(filter command line environment,$(origin PRODUCT)),$(origin PRODUCT),$(if $(SAVED_PRODUCT),$(PRODUCT_FILE),默认)))"

sync-list: ## 查看同步清单（远端路径 -> 设备路径）
	@PRODUCT='$(PRODUCT)' $(SYNC_SCRIPT) --list

sync-reboot: ## 拉取 + 推送，完成后重启设备
	@$(SYNC_ENV) $(SYNC_SCRIPT) --reboot $(SYNC_ARGS)
