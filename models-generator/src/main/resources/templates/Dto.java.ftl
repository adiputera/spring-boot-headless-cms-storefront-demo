package ${packageName};

<#list imports as imp>
import ${imp};
</#list>

/**
 * Generated DTO for ${className}.
 */
<#if lombokAnnotations?has_content>
<#list lombokAnnotations as ann>
${ann}
</#list>
</#if>
<#if dto.polymorphic??>
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "${dto.polymorphic.property!"type"}", visible = ${(dto.polymorphic.visible!true)?c})
<#if dto.polymorphic.subTypes?has_content>
@JsonSubTypes({
<#list dto.polymorphic.subTypes as st>
    @JsonSubTypes.Type(value = ${st.type}.class, name = "${st.name}")<#if st_has_next>,</#if>
</#list>
})
</#if>
</#if>
<#if dto.annotations?has_content>
<#list dto.annotations as ann>
${ann}
</#list>
</#if>
public <#if dto.isAbstract?? && dto.isAbstract>abstract </#if>class ${className}<#if dto.extends??> extends ${dto.extends}</#if> {
<#if dto.attributes??>
<#list dto.attributes as attrName, attrDef>

    <#if attrDef.validationAnnotations?has_content>
    <#list attrDef.validationAnnotations as vann>
    ${vann}
    </#list>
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
}
