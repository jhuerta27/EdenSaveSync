package com.jotasoft.edensavesync.data.storage.shizuku;

interface IShizukuFileService {
    void destroy() = 16777114;
    String scanSavesJson(String savesDirPath) = 1;
    String scanSingleSaveJson(String savesDirPath, String titleId) = 2;
    boolean exportTitleSaveToZip(String savesDirPath, String titleId, String targetZipPath) = 3;
    boolean importTitleSaveFromZip(String savesDirPath, String titleId, String sourceZipPath) = 4;
    String scanArmsX2SavesJson(String armsX2FilesDirPath) = 5;
    String scanSingleArmsX2SaveJson(String armsX2FilesDirPath, String titleId) = 6;
    boolean exportArmsX2SaveToZip(String armsX2FilesDirPath, String titleId, String targetZipPath) = 7;
    boolean importArmsX2SaveFromZip(String armsX2FilesDirPath, String titleId, String sourceZipPath) = 8;
    String scanArmsX1SavesJson(String armsX1FilesDirPath) = 9;
    String scanSingleArmsX1SaveJson(String armsX1FilesDirPath, String titleId) = 10;
    boolean exportArmsX1SaveToZip(String armsX1FilesDirPath, String titleId, String targetZipPath) = 11;
    boolean importArmsX1SaveFromZip(String armsX1FilesDirPath, String titleId, String sourceZipPath) = 12;
    String scanArmsX3SavesJson(String armsX3FilesDirPath) = 13;
    String scanSingleArmsX3SaveJson(String armsX3FilesDirPath, String titleId) = 14;
    boolean exportArmsX3SaveToZip(String armsX3FilesDirPath, String titleId, String targetZipPath) = 15;
    boolean importArmsX3SaveFromZip(String armsX3FilesDirPath, String titleId, String sourceZipPath) = 16;
}
