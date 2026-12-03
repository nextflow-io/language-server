NF_LANG_DIR ?= ../worktrees/nextflow/handwritten-parser/nextflow
NF_LANG_REPO = $(abspath $(NF_LANG_DIR))/build/nf-lang-repo

compile: nf-lang
	./gradlew shadowJar -PnfLangRepo=$(NF_LANG_REPO)

# publish nf-lang from NF_LANG_DIR to its dedicated local repo (not ~/.m2)
nf-lang:
	(cd $(NF_LANG_DIR) && ./gradlew :nf-lang:publishToMavenLocal -Dmaven.repo.local=$(NF_LANG_REPO))

test:
ifndef class
	./gradlew test -PnfLangRepo=$(NF_LANG_REPO)
else
	./gradlew test -PnfLangRepo=$(NF_LANG_REPO) --tests ${class}
endif

install:
ifndef VERSION
	$(error VERSION is required, e.g. `VERSION=<version> make install`)
endif
	./gradlew bundle -Pversion=$(VERSION)
	scripts/install.sh --version $(VERSION)

.PHONY: nf-lang bundle bundle-all
bundle:
	./gradlew bundle

bundle-all:
	./gradlew bundleAll

.PHONY: bench bench-compare
bench:
	./gradlew shadowJar
	scripts/bench-workspace.sh
	python3 scripts/bench.py --workspace build/bench/rnaseq

bench-compare:
	scripts/bench-workspace.sh
	scripts/bench-compare.sh --base main

clean:
	./gradlew clean
