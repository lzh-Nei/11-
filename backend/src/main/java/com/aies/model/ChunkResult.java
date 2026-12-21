package com.aies.model;

/**
 * 单个分片的接收结果（ok=false 表示该分片需要重传）。
 *
 * @param ok 操作是否成功
 * @param chunkIndex 分片序号
 * @param md5 内容校验值
 * @param message 操作结果说明
 */
public record ChunkResult(boolean ok, int chunkIndex, String md5, String message) {
}
