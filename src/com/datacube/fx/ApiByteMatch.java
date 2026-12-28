package com.datacube.fx;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.concurrent.CancellationException;

/** One pass over the receipt. Keep only the requested match, even for millions of repeated bytes. */
record ApiByteMatch(int offset, int length, int ordinal, int total) {
    static ApiByteMatch find(ByteBuffer bytes, String input, int current, boolean previous) {
        var text = input.strip();
        if (text.isEmpty() || text.length() > 512 || !text.matches("(?:[0-9a-fA-F]{2}[ \\t]*+){1,64}")) {
            throw new IllegalArgumentException("请输入 1 至 64 个十六进制字节，例如 00 FF 41");
        }
        var pattern = HexFormat.of().parseHex(text.replace(" ","").replace("\t",""));
        int[] prefix = new int[pattern.length];
        for (int i=1, j=0;i<pattern.length;i++) {
            while (j > 0 && pattern[i] != pattern[j]) j = prefix[j-1];
            if (pattern[i] == pattern[j]) j++;
            prefix[i] = j;
        }
        int first = -1, last = -1, found = -1, ordinal = 0, count = 0;
        for (int i=0, j=0;i<bytes.limit();i++) {
            if ((i & 0x3fff) == 0 && Thread.currentThread().isInterrupted()) throw new CancellationException();
            byte b = bytes.get(i);
            while (j > 0 && b != pattern[j]) j = prefix[j-1];
            if (b == pattern[j]) j++;
            if (j == pattern.length) {
                last = i-j+1;
                if (count++ == 0) first = last;
                if (previous ? last < current : found < 0 && last > current) {
                    found = last;
                    ordinal = count;
                }
                j = prefix[j-1];
            }
        }
        if (found < 0 && count != 0) {
            found = previous ? last : first;
            ordinal = previous ? count : 1;
        }
        return new ApiByteMatch(found,pattern.length,ordinal,count);
    }
}
