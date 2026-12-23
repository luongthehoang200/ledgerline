# Uses the JDK in .tools if present, otherwise whatever JAVA_HOME points to.
ifneq ($(wildcard .tools/jdk/Contents/Home),)
export JAVA_HOME := $(CURDIR)/.tools/jdk/Contents/Home
endif

.PHONY: run test failure-test mcp-test dashboard

run: dashboard mcp/node_modules
	./mvnw -q spring-boot:test-run

test:
	./mvnw -q test

# Not part of `make test`: starts and kills the app as a separate process.
failure-test:
	./mvnw -q test -Dtest=FailureRun

# Needs a freshly started `make run` in another terminal.
mcp-test: mcp/node_modules
	cd mcp && npm test

dashboard: dashboard/node_modules
	cd dashboard && npm run build

%/node_modules: %/package-lock.json
	cd $* && npm ci --no-fund --no-audit && touch node_modules
