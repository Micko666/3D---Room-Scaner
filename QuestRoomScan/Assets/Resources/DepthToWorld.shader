Shader "RoomScan/DepthToWorld"
{
    // Reconstructs a WORLD-SPACE position for every depth texel of Meta's Environment
    // Depth texture and writes it (xyz) into an RGBAFloat render target (a = 1 valid, 0 = no data).
    // Reads the global depth vars that EnvironmentDepthManager publishes each frame.
    Properties { _MainTex ("", 2D) = "white" {} }
    SubShader
    {
        Cull Off ZWrite Off ZTest Always
        Pass
        {
            CGPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "UnityCG.cginc"

            // Globals published by EnvironmentDepthManager (auto-bound to regular shaders).
            UNITY_DECLARE_TEX2DARRAY(_EnvironmentDepthTexture);
            float4x4 _EnvironmentDepthReprojectionMatrices[2];

            struct appdata { float4 vertex : POSITION; float2 uv : TEXCOORD0; };
            struct v2f { float4 pos : SV_POSITION; float2 uv : TEXCOORD0; };

            v2f vert (appdata v) { v2f o; o.pos = UnityObjectToClipPos(v.vertex); o.uv = v.uv; return o; }

            // Full 4x4 inverse (cofactor method).
            float4x4 inverse4x4(float4x4 m)
            {
                float a00=m[0][0],a01=m[0][1],a02=m[0][2],a03=m[0][3];
                float a10=m[1][0],a11=m[1][1],a12=m[1][2],a13=m[1][3];
                float a20=m[2][0],a21=m[2][1],a22=m[2][2],a23=m[2][3];
                float a30=m[3][0],a31=m[3][1],a32=m[3][2],a33=m[3][3];
                float b00=a00*a11-a01*a10, b01=a00*a12-a02*a10, b02=a00*a13-a03*a10;
                float b03=a01*a12-a02*a11, b04=a01*a13-a03*a11, b05=a02*a13-a03*a12;
                float b06=a20*a31-a21*a30, b07=a20*a32-a22*a30, b08=a20*a33-a23*a30;
                float b09=a21*a32-a22*a31, b10=a21*a33-a23*a31, b11=a22*a33-a23*a32;
                float det=b00*b11-b01*b10+b02*b09+b03*b08-b04*b07+b05*b06;
                if (abs(det) < 1e-12) return (float4x4)0;
                float invDet = 1.0/det;
                float4x4 r;
                r[0][0]=( a11*b11-a12*b10+a13*b09)*invDet;
                r[0][1]=(-a01*b11+a02*b10-a03*b09)*invDet;
                r[0][2]=( a31*b05-a32*b04+a33*b03)*invDet;
                r[0][3]=(-a21*b05+a22*b04-a23*b03)*invDet;
                r[1][0]=(-a10*b11+a12*b08-a13*b07)*invDet;
                r[1][1]=( a00*b11-a02*b08+a03*b07)*invDet;
                r[1][2]=(-a30*b05+a32*b02-a33*b01)*invDet;
                r[1][3]=( a20*b05-a22*b02+a23*b01)*invDet;
                r[2][0]=( a10*b10-a11*b08+a13*b06)*invDet;
                r[2][1]=(-a00*b10+a01*b08-a03*b06)*invDet;
                r[2][2]=( a30*b04-a31*b02+a33*b00)*invDet;
                r[2][3]=(-a20*b04+a21*b02-a23*b00)*invDet;
                r[3][0]=(-a10*b09+a11*b07-a12*b06)*invDet;
                r[3][1]=( a00*b09-a01*b07+a02*b06)*invDet;
                r[3][2]=(-a30*b03+a31*b01-a32*b00)*invDet;
                r[3][3]=( a20*b03-a21*b01+a22*b00)*invDet;
                return r;
            }

            float4 frag (v2f i) : SV_Target
            {
                float depthEye = UNITY_SAMPLE_TEX2DARRAY(_EnvironmentDepthTexture, float3(i.uv, 0.0)).r;
                float depthNdc = depthEye * 2.0 - 1.0;
                if (depthNdc >= 0.99999) return float4(0,0,0,0); // sky / no data

                float4 clip = float4(i.uv.x * 2.0 - 1.0, i.uv.y * 2.0 - 1.0, depthNdc, 1.0);
                float4x4 invM = inverse4x4(_EnvironmentDepthReprojectionMatrices[0]);
                float4 worldH = mul(invM, clip);
                if (abs(worldH.w) < 1e-9) return float4(0,0,0,0);
                float3 world = worldH.xyz / worldH.w;
                return float4(world, 1.0);
            }
            ENDCG
        }
    }
}
