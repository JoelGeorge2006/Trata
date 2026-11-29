# Trata packet v1: run the shared vectors in all three languages.
#   make -C packet test          # everything (what CI runs)
#   make -C packet vectors       # regenerate vectors/v1.json and c/test/vectors.h (spec change only!)

PY ?= python3
CC ?= cc
BUILD ?= build
CSTRICT = -std=c99 -Wall -Wextra -Wpedantic -Wconversion -Wsign-conversion -Wshadow -Werror
SAN ?= -fsanitize=address,undefined -fno-omit-frame-pointer
C_SRC = c/trata_packet.c c/test/test_vectors.c

.PHONY: test vectors vectors-check test-python test-c test-c32 test-kotlin clean

test: vectors-check test-python test-c test-kotlin

vectors:
	$(PY) tools/make_vectors.py
	$(PY) tools/gen_c_vectors.py

vectors-check:
	$(PY) tools/make_vectors.py --check
	$(PY) tools/gen_c_vectors.py --check

test-python:
	$(PY) -m unittest discover -s python/tests

test-c:
	@mkdir -p $(BUILD)
	$(CC) $(CSTRICT) $(SAN) -g $(C_SRC) -o $(BUILD)/test_vectors
	./$(BUILD)/test_vectors

# 32-bit build (ESP32 is 32-bit: catches int/long width assumptions). Needs gcc-multilib on Linux.
test-c32:
	@mkdir -p $(BUILD)
	$(CC) -m32 $(CSTRICT) -g $(C_SRC) -o $(BUILD)/test_vectors32
	./$(BUILD)/test_vectors32

test-kotlin:
	cd kotlin && ./gradlew test --console=plain -q

clean:
	rm -rf $(BUILD) kotlin/build
