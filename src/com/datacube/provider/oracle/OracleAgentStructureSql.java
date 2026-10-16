package com.datacube.provider.oracle;

/** Fixed identity/column/key projection. Every row comes from one statement observation. */
final class OracleAgentStructureSql {
    private OracleAgentStructureSql(){}
    static final String NAMES="SELECT OBJECT_NAME, OBJECT_TYPE, OBJECT_ID FROM SYS.ALL_OBJECTS "
            +"WHERE OWNER = ? AND OBJECT_TYPE IN ('TABLE','VIEW') AND SUBOBJECT_NAME IS NULL ORDER BY OBJECT_NAME, OBJECT_TYPE, OBJECT_ID";
    static final String SQL="""
        WITH obj AS (
          SELECT OWNER AS schema_name, OBJECT_NAME AS object_name, OBJECT_TYPE AS object_kind,
                 CAST(OBJECT_ID AS VARCHAR2(40)) AS object_token
          FROM SYS.ALL_OBJECTS WHERE OWNER = ? AND OBJECT_NAME = ? AND OBJECT_TYPE IN ('TABLE','VIEW') AND SUBOBJECT_NAME IS NULL
        ), cols AS (
          SELECT c.OWNER,c.TABLE_NAME,c.COLUMN_NAME,c.COLUMN_ID,c.DATA_TYPE,c.DATA_TYPE_OWNER,
                 c.DATA_LENGTH,c.DATA_PRECISION,c.DATA_SCALE,CASE WHEN c.DATA_TYPE='DATE' THEN 0 WHEN c.DATA_TYPE LIKE 'TIMESTAMP%' THEN c.DATA_SCALE END AS datetime_precision,c.NULLABLE,o.object_token,o.object_kind FROM SYS.ALL_TAB_COLUMNS c
          JOIN obj o ON c.OWNER=o.schema_name AND c.TABLE_NAME=o.object_name
        ), facts AS (
          SELECT 0 AS section, 'OBJECT' AS row_kind,o.object_token,o.object_kind,o.object_name AS name,
            CAST(NULL AS NUMBER) AS ordinal,CAST(NULL AS VARCHAR2(4000)) AS type_name,CAST(NULL AS VARCHAR2(128)) AS type_schema,
            CAST(NULL AS VARCHAR2(16)) AS type_visibility,CAST(NULL AS NUMBER) AS type_length,CAST(NULL AS NUMBER) AS type_precision,
            CAST(NULL AS NUMBER) AS type_scale,CAST(NULL AS VARCHAR2(16)) AS nullable,CAST(NULL AS VARCHAR2(4000)) AS comment_text,
            CAST(NULL AS VARCHAR2(128)) AS constraint_token,CAST(NULL AS VARCHAR2(128)) AS constraint_name,CAST(NULL AS VARCHAR2(16)) AS key_kind,
            CAST(NULL AS NUMBER) AS arity,CAST(NULL AS VARCHAR2(32)) AS validation,CAST(NULL AS VARCHAR2(32)) AS enforcement,
            CAST(NULL AS VARCHAR2(32)) AS deferrable,CAST(NULL AS VARCHAR2(32)) AS deferred,
            CAST(NULL AS VARCHAR2(128)) AS target_schema,CAST(NULL AS VARCHAR2(128)) AS target_name,
            CAST(NULL AS VARCHAR2(128)) AS target_column,CAST(NULL AS VARCHAR2(32)) AS target_visibility,
            CAST(NULL AS VARCHAR2(40)) AS target_token,CAST(NULL AS VARCHAR2(32)) AS length_unit,
            CAST(NULL AS NUMBER) AS precision_radix,CAST(NULL AS VARCHAR2(32)) AS type_category,CAST(NULL AS NUMBER) AS datetime_precision FROM obj o
          UNION ALL
          SELECT 1,'COLUMN',c.object_token,c.object_kind,c.COLUMN_NAME,c.COLUMN_ID,
            CASE WHEN c.DATA_TYPE_OWNER IS NULL OR c.DATA_TYPE_OWNER=c.OWNER THEN c.DATA_TYPE END,
            CASE WHEN c.DATA_TYPE_OWNER=c.OWNER THEN c.DATA_TYPE_OWNER END,
            CASE WHEN c.DATA_TYPE_OWNER IS NULL OR c.DATA_TYPE_OWNER=c.OWNER THEN 'VISIBLE' ELSE 'REDACTED' END,
            c.DATA_LENGTH,c.DATA_PRECISION,c.DATA_SCALE,
            CASE c.NULLABLE WHEN 'Y' THEN 'TRUE' WHEN 'N' THEN 'FALSE' ELSE 'UNKNOWN' END,
            SUBSTR(cm.COMMENTS,1,4097),NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,
            NULL,CASE WHEN c.DATA_LENGTH IS NOT NULL THEN 'BYTES' ELSE 'UNKNOWN' END,
            CASE c.DATA_TYPE WHEN 'FLOAT' THEN 2 WHEN 'NUMBER' THEN 10 ELSE NULL END,
            CASE WHEN c.DATA_TYPE_OWNER IS NULL THEN 'BUILTIN' WHEN c.DATA_TYPE_OWNER=c.OWNER THEN 'USER_DEFINED' ELSE 'REDACTED' END,c.datetime_precision
          FROM cols c LEFT JOIN SYS.ALL_COL_COMMENTS cm ON cm.OWNER=c.OWNER AND cm.TABLE_NAME=c.TABLE_NAME AND cm.COLUMN_NAME=c.COLUMN_NAME
          UNION ALL
          SELECT 2,'KEY_MEMBER',o.object_token,o.object_kind,visible.COLUMN_NAME,cc.POSITION,
            NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,
            o.object_token||':'||LENGTH(k.OWNER)||':'||k.OWNER||':'||LENGTH(k.TABLE_NAME)||':'||k.TABLE_NAME||':'||k.CONSTRAINT_NAME,k.CONSTRAINT_NAME,
            CASE k.CONSTRAINT_TYPE WHEN 'P' THEN 'PK' WHEN 'U' THEN 'UK' WHEN 'R' THEN 'FK' END,
            (SELECT COUNT(*) FROM SYS.ALL_CONS_COLUMNS allcc WHERE allcc.OWNER=k.OWNER AND allcc.TABLE_NAME=k.TABLE_NAME AND allcc.CONSTRAINT_NAME=k.CONSTRAINT_NAME),
            CASE k.VALIDATED WHEN 'VALIDATED' THEN 'VALIDATED' WHEN 'NOT VALIDATED' THEN 'NOT_VALIDATED' ELSE 'UNKNOWN' END,
            CASE k.STATUS WHEN 'ENABLED' THEN 'ENABLED' WHEN 'DISABLED' THEN 'DISABLED' ELSE 'UNKNOWN' END,
            CASE k.DEFERRABLE WHEN 'DEFERRABLE' THEN 'TRUE' WHEN 'NOT DEFERRABLE' THEN 'FALSE' ELSE 'UNKNOWN' END,
            CASE k.DEFERRED WHEN 'DEFERRED' THEN 'TRUE' WHEN 'IMMEDIATE' THEN 'FALSE' ELSE 'UNKNOWN' END,
            CASE WHEN targetcol.COLUMN_NAME IS NOT NULL THEN ref.OWNER END,
            CASE WHEN targetcol.COLUMN_NAME IS NOT NULL THEN ref.TABLE_NAME END,targetcol.COLUMN_NAME,
            CASE WHEN k.CONSTRAINT_TYPE<>'R' THEN 'NONE' WHEN targetcol.COLUMN_NAME IS NOT NULL THEN 'VISIBLE' ELSE 'REDACTED' END,
            CASE WHEN targetcol.COLUMN_NAME IS NOT NULL THEN CAST(targetobj.OBJECT_ID AS VARCHAR2(40)) END,NULL,NULL,NULL,NULL
          FROM obj o JOIN SYS.ALL_CONSTRAINTS k ON k.OWNER=o.schema_name AND k.TABLE_NAME=o.object_name AND k.CONSTRAINT_TYPE IN ('P','U','R')
          LEFT JOIN SYS.ALL_CONS_COLUMNS cc ON cc.OWNER=k.OWNER AND cc.TABLE_NAME=k.TABLE_NAME AND cc.CONSTRAINT_NAME=k.CONSTRAINT_NAME
          LEFT JOIN cols visible ON visible.COLUMN_NAME=cc.COLUMN_NAME
          LEFT JOIN SYS.ALL_CONSTRAINTS ref ON ref.OWNER=o.schema_name AND ref.OWNER=k.R_OWNER AND ref.CONSTRAINT_NAME=k.R_CONSTRAINT_NAME AND ref.CONSTRAINT_TYPE IN ('P','U')
          LEFT JOIN SYS.ALL_CONS_COLUMNS rc ON rc.OWNER=ref.OWNER AND rc.TABLE_NAME=ref.TABLE_NAME AND rc.CONSTRAINT_NAME=ref.CONSTRAINT_NAME AND rc.POSITION=cc.POSITION
          LEFT JOIN SYS.ALL_TAB_COLUMNS targetcol ON targetcol.OWNER=ref.OWNER AND targetcol.TABLE_NAME=ref.TABLE_NAME AND targetcol.COLUMN_NAME=rc.COLUMN_NAME
          LEFT JOIN SYS.ALL_OBJECTS targetobj ON targetobj.OWNER=ref.OWNER AND targetobj.OBJECT_NAME=ref.TABLE_NAME AND targetobj.OBJECT_TYPE='TABLE' AND targetobj.SUBOBJECT_NAME IS NULL
        ) SELECT row_kind,object_token,object_kind,name,ordinal,type_name,type_schema,type_visibility,type_length,type_precision,type_scale,
          nullable,comment_text,constraint_token,constraint_name,key_kind,arity,validation,enforcement,deferrable,deferred,
          target_schema,target_name,target_column,target_visibility,target_token,length_unit,precision_radix,type_category,datetime_precision FROM facts ORDER BY section,constraint_token,ordinal
        """;
}
