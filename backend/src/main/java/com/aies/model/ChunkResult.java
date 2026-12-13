package com.aies.model;

/**
 * 单个分片的接收结果（ok=false 表示该分片需要重传）。
 *
 * @param ok 是否成功
 * @param chunkIndex 分块下标
 * @param md5 MD5 摘要
 * @param message 消息内容
 */
public record ChunkResult(boolean ok, int chunkIndex, String md5, String message) {
}
