package ${packageName};

<#list imports as imp>
import ${imp};
</#list>

/**
 * Generated Entity for ${modelName}.
 */
<#if model.mappedSuperclass?? && model.mappedSuperclass>
@MappedSuperclass
</#if>
<#if isEntity>
@Entity
</#if>
<#if model.table??>
@Table(name = "${model.table}"<#if model.uniqueConstraints?has_content>,
    uniqueConstraints = {
        <#list model.uniqueConstraints as uc>
        @UniqueConstraint(<#if uc.name??>name = "${uc.name}", </#if>columnNames = {<#list uc.columns as col>"${col}"<#if col_has_next>, </#if></#list>})<#if uc_has_next>,</#if>
        </#list>
    }</#if><#if model.indexes?has_content>,
    indexes = {
        <#list model.indexes as idx>
        @Index(name = "${idx.name}", columnList = "<#list idx.columns as col>${col}<#if col_has_next>, </#if></#list>"<#if idx.unique?? && idx.unique>, unique = true</#if>)<#if idx_has_next>,</#if>
        </#list>
    }</#if>)
</#if>
<#if model.inheritance??>
@Inheritance(strategy = InheritanceType.${model.inheritance})
</#if>
<#if lombokAnnotations?has_content>
<#list lombokAnnotations as ann>
${ann}
</#list>
</#if>
<#if model.component??>
@CmsComponent(displayName = "${model.component.displayName?j_string}", description = "${model.component.description?j_string}")
</#if>
<#if model.annotations?has_content>
<#list model.annotations as ann>
${ann}
</#list>
</#if>
public <#if model.isAbstract?? && model.isAbstract>abstract </#if>class ${modelName}<#if model.extends??> extends ${model.extends}</#if> {
<#if model.attributes??>
<#list model.attributes as attrName, attrDef>

    <#if attrDef.isPrimaryKey?? && attrDef.isPrimaryKey>
    @Id
    <#if attrDef.generator?? && attrDef.generator == "UUID">
    @GeneratedValue(strategy = GenerationType.UUID)
    <#else>
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    </#if>
    </#if>
    <#if attrDef.validationAnnotations?has_content>
    <#list attrDef.validationAnnotations as vann>
    ${vann}
    </#list>
    </#if>
    <#if attrDef.enumerated??>
    @Enumerated(EnumType.${attrDef.enumerated})
    </#if>
    <#if attrDef.relationAnnotations?has_content>
    <#list attrDef.relationAnnotations as rann>
    ${rann}
    </#list>
    </#if>
    <#if attrDef.columnAnnotation??>
    ${attrDef.columnAnnotation}
    </#if>
    <#if attrDef.metadataFieldAnnotation??>
    ${attrDef.metadataFieldAnnotation}
    </#if>
    <#if attrDef.annotations?has_content>
    <#list attrDef.annotations as ann>
    ${ann}
    </#list>
    </#if>
    <#if attrDef.defaultValue?? && hasBuilder>
    @Builder.Default
    </#if>
    private ${attrDef.type} ${attrName}<#if attrDef.defaultValue??> = ${attrDef.defaultValue}</#if>;
</#list>
</#if>
<#if model.syncKey??>

    @Override
    public String getSyncKey() {
        <#if model.syncKey.expression??>
        return ${model.syncKey.expression};
        <#else>
        return this.${model.syncKey.field};
        </#if>
    }

    @Override
    public String getSyncKeyFieldName() {
        return "${model.syncKey.fieldName!model.syncKey.field}";
    }
</#if>
<#if model.searchResult??>

    @Override
    public ItemSearchResultDTO toItemSearchResultDTO() {
        return new ItemSearchResultDTO(${model.searchResult.id}, ${model.searchResult.label}, ${model.searchResult.subLabel});
    }
</#if>
<#if model.prePersist??>

    @PrePersist
    <#if model.prePersist.override?? && model.prePersist.override>
    @Override
    </#if>
    protected void onCreate() {
        <#if model.prePersist.callSuper?? && model.prePersist.callSuper>
        super.onCreate();
        </#if>
        <#list model.prePersistLines as line>
        ${line}
        </#list>
    }
</#if>
<#if model.component??>

    @Override
    public ComponentType getType() {
        return ComponentType.${model.component.type};
    }
</#if>
<#if model.abstractMethods?has_content>
<#list model.abstractMethods as am>

    public abstract ${am.returnType} ${am.name}();
</#list>
</#if>
}
