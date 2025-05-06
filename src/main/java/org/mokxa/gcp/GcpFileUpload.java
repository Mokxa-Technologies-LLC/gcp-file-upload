package org.mokxa.gcp;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.lib.FileUpload;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormBuilderPalette;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.FormStoreBinder;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;
import org.joget.directory.model.User;
import org.joget.plugin.base.PluginWebSupport;
import org.joget.commons.util.SetupManager;

public class GcpFileUpload extends FileUpload implements PluginWebSupport {
    FormStoreBinder storeBinder;
    
    @Override
    public String getName() {
        return "Google Cloud Storage File Upload";
    }

    @Override
    public String getVersion() {
        return "1.0.0";
    }

    @Override
    public String getDescription() {
        return "File Upload Element to integrate with Google Cloud Storage";
    }
    
    @Override
    public String getFormBuilderCategory() {
        return FormBuilderPalette.CATEGORY_CUSTOM;
    }
    
    @Override
    public String getLabel() {
        return "GCP File Upload";
    }
    
    @Override
    public String getPropertyOptions() {
        return AppUtil.readPluginResource(getClass().getName(), "/properties/form/fileUpload.json", null, true, "message/form/FileUpload");
    }
    
    @Override
    public FormStoreBinder getStoreBinder() {
        LogUtil.info("Inside FormStoreBinder", "------");
        String bucket = getPropertyString("bucket");
        String folderName = getPropertyString("folder");
        String credentialsPath = getUploadedFilePath("credentials"); // correct source of file

        if (storeBinder == null) {
            storeBinder = new GcpFileBinder(bucket, folderName, credentialsPath); // pass credentialsPath
        }
        return storeBinder;
    }
    
 

    @Override
    public String renderTemplate(FormData formData, Map dataModel) {
        try {
            LogUtil.info("Inside renderTemplate", "------");
            LogUtil.info("Inside renderTemplate Bucket", getPropertyString("bucket"));

            String template = "fileUpload.ftl";
            boolean includeMetaData = dataModel.get("includeMetaData") != null && Boolean.parseBoolean(dataModel.get("includeMetaData").toString());

            if (includeMetaData) {
                try {
                    // Create an instance of GcpFileBinder
                    GcpFileBinder binder = new GcpFileBinder(
                        getPropertyString("bucket"),
                        getPropertyString("folder"),
                        getPropertyString("credentials")
                    );

                    binder.getClient(); // Call the instance method
                } catch (Exception e) {
                    LogUtil.error(getClassName(), e, "Error initializing GCP client in renderTemplate");
                    dataModel.put("error", e.getLocalizedMessage());
                }
            }

            String[] values = FormUtil.getElementPropertyValues(this, formData);
            String storedValue = formData.getStoreBinderDataProperty(this);
            LogUtil.info("Inside renderTemplate : storedValue", storedValue);

            if (storedValue != null) {
                values = storedValue.split(";");
            }

            Map<String, String> tempFilePaths = new HashMap<>();
            Map<String, String> filePaths = new HashMap<>();

            String primaryKeyValue = getPrimaryKeyValue(formData);
            String formDefId = "";
            Form form = FormUtil.findRootForm(this);

            if (form != null) {
                formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
            }

            String appId = "";
            String appVersion = "";

            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            if (appDef != null) {
                appId = appDef.getId();
                appVersion = appDef.getVersion().toString();
            }

            for (String value : values) {
                File file = FileManager.getFileByPath(value);

                if (file != null) {
                    tempFilePaths.put(value, file.getName());
                } else if (value != null && !value.isEmpty()) {
                    String fileName = value;
                    String encodedFileName = fileName;

                    try {
                        encodedFileName = URLEncoder.encode(fileName, "UTF8").replaceAll("\\+", "%20");
                    } catch (UnsupportedEncodingException ex) {
                        LogUtil.error(getClassName(), ex, "Error encoding file name");
                    }

                    String filePath = "/web/json/app/" + appId + "/" + appVersion + "/plugin/org.joget.GcpFileUpload/service?_fd=" + formDefId + "&_pk=" + primaryKeyValue + "&_fn=" + encodedFileName;

                    if (Boolean.parseBoolean(getPropertyString("attachment"))) {
                        filePath += "&attachment=true";
                    }

                    filePaths.put(filePath, value);
                }
            }

            if (!tempFilePaths.isEmpty()) {
                dataModel.put("tempFilePaths", tempFilePaths);
            }

            if (!filePaths.isEmpty()) {
                dataModel.put("filePaths", filePaths);
            }

            String html = FormUtil.generateElementHtml(this, formData, template, dataModel);

            if (includeMetaData) {
                html = html.replace("<div class=\"form-fileupload\">", "<span class=\"form-floating-label\">Google Cloud Storage</span><div class=\"form-fileupload\">");
            }

            return html;
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "Error in renderTemplate");
            e.printStackTrace();
        }
        return null;
    }

    public String getUploadedFilePath(String paramName) {
        String filePath = null;
        try {
            Object property = getProperty(paramName);
            if (property != null && property instanceof String) {
                String filename = (String) property; // This gives you "credential.json"
                LogUtil.info("Configured filename for param " + paramName, filename);

                // Try standard file path
                filePath = filename;
                File file = FileManager.getFileByPath(filePath);
                if (file != null && file.exists()) {
                    LogUtil.info("Primary File Path", file.getAbsolutePath());
                    return file.getAbsolutePath();
                }

                // Fallback to app_resources
                AppDefinition appDef = AppUtil.getCurrentAppDefinition();
                LogUtil.info("AppDef", String.valueOf(appDef));
                if (appDef != null) {
                    String appId = appDef.getId(); // e.g. "file_upload"
                    String appVersion = appDef.getVersion().toString(); // e.g. "1"
                    Path baseDir = Paths.get(SetupManager.getBaseDirectory()).normalize().toAbsolutePath();
                    Path resourcePath = baseDir.resolve(Paths.get("app_resources", appId, appVersion, filename));
                    File resourceFile = resourcePath.toFile();

                    LogUtil.info("Fallback File Path", resourceFile.getAbsolutePath());

                    if (resourceFile.exists()) {
                        return resourceFile.getAbsolutePath();
                    } else {
                        LogUtil.warn(getClassName(), "File not found at fallback path: " + resourceFile.getAbsolutePath());
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "Error retrieving uploaded file path");
        }
        return null;
    }


}
