package org.mokxa.gcp;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletResponse;

import org.joget.apps.form.model.AbstractSubForm;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormBinder;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.model.FormStoreBinder;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;

import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.gax.paging.Page;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;

public class GcpFileBinder extends FormBinder implements FormStoreBinder {
    private static Storage storage;

    private String bucket;
    private String folderName;
    private String credentials;

    public GcpFileBinder(String bucket, String folderName, String credentials) {
        this.bucket = bucket;
        this.folderName = folderName;
        this.credentials = credentials;
    }

    public String getName() { return "GCP File Store Binder"; }
    public String getVersion() { return "8.0.0"; }
    public String getDescription() { return "Store Binder used by GCP File Upload Field"; }
    public String getLabel() { return "GCP File Store Binder"; }
    public String getClassName() { return getClass().getName(); }
    public String getPropertyOptions() { return ""; }

    public FormRowSet store(Element element, FormRowSet rows, FormData formData) {
        LogUtil.info(getClassName(), "Uploading files to GCP...");

        if (rows == null || rows.isEmpty()) return null;

        Form form = FormUtil.findRootForm(element);
        String tableName = form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);

        Element parent = element.getParent();
        if (parent instanceof AbstractSubForm) parent = parent.getParent();
        while (parent != null && parent.getStoreBinder() == null) parent = parent.getParent();

        FormRow currentRow = rows.get(0);

        if (parent != null && parent.getStoreBinder() != null) {
            FormRowSet parentRows = formData.getStoreBinderData(parent.getStoreBinder());
            FormRow parentRow = (parentRows != null && parentRows.size() == 1) ? parentRows.get(0) : new FormRow();
            String primaryKey = parent.getPrimaryKeyValue(formData);

            try {
                Storage storageClient = getClient();

                // Track current files in GCP
                Set<String> uploadedKeys = new HashSet<>();

                Map<String, String[]> tempFilePathMap = currentRow.getTempFilePathMap();
                if (tempFilePathMap != null && !tempFilePathMap.isEmpty()) {
                    for (String fieldId : tempFilePathMap.keySet()) {
                        String[] paths = tempFilePathMap.get(fieldId);
                        if (paths != null) {
                            for (String path : paths) {
                                if (path != null && !path.endsWith(FileManager.THUMBNAIL_EXT)) {
                                    File file = FileManager.getFileByPath(path);
                                    if (file != null) {
                                        String fileName = validateFileName(tableName, primaryKey, file.getName());
                                        String key = getFileKey(tableName, primaryKey, fileName);
                                        uploadedKeys.add(key);
                                        storageClient.create(BlobInfo.newBuilder(bucket, key).build(), Files.readAllBytes(file.toPath()));
                                    }
                                }
                            }
                        }
                    }
                }

                // Cleanup deleted files
                String gcpFolderPath = getFileKey(tableName, primaryKey, "");
                Page<Blob> blobs = storageClient.list(bucket, Storage.BlobListOption.prefix(gcpFolderPath));
                for (Blob blob : blobs.iterateAll()) {
                    if (!uploadedKeys.contains(blob.getName())) {
                        LogUtil.info(getClassName(), "Deleting old GCP file: " + blob.getName());
                        blob.delete();
                    }
                }

                Map<String, String[]> tempMap = currentRow.getTempFilePathMap();
                if (tempMap != null) {
                    tempMap.clear();
                }
                parentRow.putAll(currentRow);
             } catch (GoogleJsonResponseException | StorageException e) {
            	 LogUtil.info("catched Exception here", "----------");
                int statusCode = -1;
                if (e instanceof GoogleJsonResponseException) {
                    statusCode = ((GoogleJsonResponseException) e).getStatusCode();
                } else if (e instanceof com.google.cloud.storage.StorageException) {
                    statusCode = ((com.google.cloud.storage.StorageException) e).getCode();
                }

                if (statusCode == 404) {
                    LogUtil.error("GcpFileUpload", e, "Bucket not found: " + e.getMessage());
                    throw new RuntimeException("Upload failed: The specified bucket does not exist.");
                } else {
                    LogUtil.error("GcpFileUpload", e, "GCS error: " + e.getMessage());
                    throw new RuntimeException("Upload failed due to a Google Cloud error: " + e.getMessage());
                }
            }catch (Exception e) {
             e.printStackTrace();
            }

        }
        return null;
    }

    public void writeFile(HttpServletResponse response, String decodedFileName, Form form, String primaryKeyValue) {
        String key = getFileKey(form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME), primaryKeyValue, decodedFileName);
        try {
            Storage storageClient = getClient();
            Blob blob = storageClient.get(BlobId.of(bucket, key));

            if (blob != null) {
                response.setContentType(blob.getContentType());
                ServletOutputStream stream = response.getOutputStream();
                stream.write(blob.getContent());
            } else {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        }catch (com.google.cloud.storage.StorageException se) {
            if (se.getCode() == 404) {
                LogUtil.error(getClassName(), se, "File or bucket not found in GCP: " + key);
                try {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND, "File or bucket not found.");
                } catch (IOException ioException) {
                    LogUtil.error(getClassName(), ioException, "Error sending 404 response");
                }
            } else {
                LogUtil.error(getClassName(), se, "StorageException while retrieving file from GCP");
            }
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "Error retrieving file from GCP");
        }
    }

    public String validateFileName(String tableName, String primaryKeyValue, String fileName) throws IOException {
        int count = 1;
        String name = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf(".")) : fileName;
        String ext = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf(".")) : "";

        Storage storageClient = getClient();
        while (storageClient.get(BlobId.of(bucket, getFileKey(tableName, primaryKeyValue, fileName))) != null) {
            fileName = name + "(" + count + ")" + ext;
            count++;
        }
        return fileName;
    }

    public Storage getClient() throws IOException {
        if (storage == null) {
            File credentialsFile = new File(credentials);
            LogUtil.info("credentialsFile", ""+credentialsFile);
            storage = StorageOptions.newBuilder()
                .setCredentials(ServiceAccountCredentials.fromStream(new FileInputStream(credentials)))
                .build()
                .getService();
        }
        return storage;
    }


    protected String getFileKey(String tableName, String primaryKeyValue, String fileName) {
        String folder = (folderName == null || folderName.isEmpty()) ? "" : folderName + "/";
        return folder + tableName + "/" + primaryKeyValue + "/" + fileName;
    }
}
